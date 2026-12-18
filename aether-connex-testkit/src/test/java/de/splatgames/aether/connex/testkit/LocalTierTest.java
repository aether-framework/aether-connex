package de.splatgames.aether.connex.testkit;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.testkit.GreetingConversation.Greeting;
import de.splatgames.aether.connex.testkit.GreetingConversation.GreetingListener;
import de.splatgames.aether.connex.testkit.GreetingConversation.Heard;
import de.splatgames.aether.connex.testkit.GreetingConversation.Hello;
import de.splatgames.aether.connex.testkit.GreetingConversation.HelloListener;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LocalTierTest extends LocalProtocolTest {

    // One length byte, one packet id, one string length and three characters of "ada". Named here so
    // that a change to the wire format fails on this line rather than on a delivery count below.
    private static final int FRAMED_HELLO_LENGTH = 6;

    @Test
    void aFrameIsDeliveredWholeUntilAFragmentationPatternIsAskedFor() {
        final Heard heard = new Heard();
        connect(GreetingConversation.protocol(), GreetingConversation.answering(),
                GreetingConversation.listening(heard), GreetingConversation.MAX_FRAME_LENGTH);

        initiatorSide().send(new Hello("ada"));

        awaitUntil(() -> !heard.names().isEmpty());
        assertThat(deliveriesToTheAcceptor())
                .as("Netty's in-memory transport delivers one write as one read, so nothing splits a "
                        + "frame here unless a test asks for it")
                .isEqualTo(1);
        assertThat(deliveriesToTheInitiator()).isEqualTo(1);
    }

    @Test
    void everyWriteIsCutIntoThePiecesTheTestNamedAndTheSamePacketStillArrives() {
        assertThat(framedLengthOf("ada")).isEqualTo(FRAMED_HELLO_LENGTH);
        final Heard heard = new Heard();
        // Six bytes cut two, three and then whatever is left: three deliveries rather than one.
        fragmentEveryWriteInto(2, 3);
        connect(GreetingConversation.protocol(), GreetingConversation.answering(),
                GreetingConversation.listening(heard), GreetingConversation.MAX_FRAME_LENGTH);

        initiatorSide().send(new Hello("ada"));

        awaitUntil(() -> !heard.names().isEmpty());
        assertThat(deliveriesToTheAcceptor())
                .as("the frame really did arrive in pieces rather than merely arriving")
                .isEqualTo(3);
        assertThat(deliveriesToTheInitiator())
                .as("the answer is cut the same way on its way back")
                .isEqualTo(3);
        assertThat(heard.names())
                .as("a packet delivered in pieces decodes into what it decodes into in one piece")
                .containsExactly("ada");
    }

    @Test
    void aFragmentationPatternIsRefusedOnceTheEndsThatWouldCarryItAreConnected() {
        final Heard heard = new Heard();
        connect(GreetingConversation.protocol(), GreetingConversation.answering(),
                GreetingConversation.listening(heard), GreetingConversation.MAX_FRAME_LENGTH);

        assertThatThrownBy(() -> fragmentEveryWriteInto(2))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("before connect");
    }

    @Test
    void aFragmentationPatternWithNoLengthsIsRefused() {
        assertThatThrownBy(this::fragmentEveryWriteInto)
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("at least one length");
    }

    @Test
    void aFragmentationPatternWithAPieceThatIsNotAtLeastOneByteIsRefused() {
        assertThatThrownBy(() -> fragmentEveryWriteInto(3, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("at least one byte");
    }

    @Test
    void awaitUntilIsRefusedOnAnEventLoopRatherThanWaitingForTheLoopThatWouldHaveToDeliver() {
        final WaitingListener waiting = new WaitingListener();
        connect(GreetingConversation.protocol(), GreetingConversation.answering(),
                (phase, connection) -> waiting, GreetingConversation.MAX_FRAME_LENGTH);

        initiatorSide().send(new Hello("ada"));

        awaitUntil(() -> waiting.refused.get() != null);
        assertThat(waiting.refused.get())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("made on the event loop");
    }

    @Test
    void aSecondConnectIsRefusedSoTheConnectionsATestHoldsStayTheOnesItsPacketsTravelOver() {
        final Heard heard = new Heard();
        connect(GreetingConversation.protocol(), GreetingConversation.answering(),
                GreetingConversation.listening(heard), GreetingConversation.MAX_FRAME_LENGTH);
        final Connection first = acceptorSide();

        assertThatThrownBy(() -> connect(GreetingConversation.protocol(), GreetingConversation.answering(),
                GreetingConversation.listening(heard), GreetingConversation.MAX_FRAME_LENGTH))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("already connected");
        assertThat(acceptorSide()).isSameAs(first);
    }

    @Test
    void askingForAConnectionBeforeConnectIsRefusedRatherThanAnsweredWithNothing() {
        assertThatThrownBy(this::acceptorSide)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("no connection yet");
        assertThatThrownBy(this::initiatorSide)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("no connection yet");
    }

    private static int framedLengthOf(final @NotNull String name) {
        final ByteBuf payload = Unpooled.buffer();
        final ByteBuf prefix = Unpooled.buffer();
        try {
            final PacketBuffer body = PacketBuffer.wrapping(payload);
            body.writeVarInt(GreetingConversation.HELLO_ID);
            body.writeString(name);
            PacketBuffer.wrapping(prefix).writeVarInt(payload.readableBytes());
            return prefix.readableBytes() + payload.readableBytes();
        } finally {
            payload.release();
            prefix.release();
        }
    }

    private final class WaitingListener implements HelloListener, GreetingListener {

        private final AtomicReference<Throwable> refused = new AtomicReference<>();

        @Override
        public void onHello(final @NotNull Hello packet) {
            // The initiating end reads no hello.
        }

        @Override
        public void onGreeting(final @NotNull Greeting packet) {
            try {
                awaitUntil(() -> true);
            } catch (final Throwable caught) {
                this.refused.set(caught);
            }
        }
    }
}
