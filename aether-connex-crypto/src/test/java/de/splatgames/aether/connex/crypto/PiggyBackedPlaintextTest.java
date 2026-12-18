package de.splatgames.aether.connex.crypto;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.PipelineSlots;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

class PiggyBackedPlaintextTest {

    private static final PhaseId HANDSHAKE = PhaseId.of("handshake");

    private static final PhaseId PLAY = PhaseId.of("play");

    private static final int HELLO_ID = 0x00;

    private static final int MAX_FRAME_LENGTH = 1024;

    private static final int LARGEST_NAME = 64;

    private static final CryptoHandover.Role ROLE = CryptoHandover.Role.ACCEPTOR;

    @Test
    void aPlaintextPacketWrittenBehindTheSwitchPacketInOneFlushClosesTheConnection() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final List<String> delivered = new ArrayList<>();
        install(channel, delivered, handingOverIntoPlay());

        assertThatThrownBy(() -> channel.writeInbound(oneFlush(channel, "switch", "piggy-backed")))
                .as("the peer sent more in the clear than the packet the handover was bound to")
                .isInstanceOf(ProtocolViolationException.class)
                .hasMessageContaining("AC3006")
                .hasMessageContaining("were already waiting in the frame decoder");
        assertThat(channel.isOpen()).isFalse();
        channel.finishAndReleaseAll();
    }

    @Test
    void nothingBehindTheSwitchPacketReachesAListenerOnceTheHandoverHasRun() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final List<String> delivered = new ArrayList<>();
        install(channel, delivered, handingOverIntoPlay());

        catchThrowable(() -> channel.writeInbound(oneFlush(channel, "switch", "piggy-backed")));

        assertThat(delivered)
                .as("the check runs on the switch itself, so the packet behind it is never decoded, "
                        + "never dispatched and never handed to the phase that would have taken it")
                .containsExactly("switch");
        channel.finishAndReleaseAll();
    }

    @Test
    void theSamePacketBehindTheSameSwitchPacketIsDeliveredWhenNoHandoverHappens() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final List<String> delivered = new ArrayList<>();
        install(channel, delivered, handover -> null);

        channel.writeInbound(oneFlush(channel, "switch", "piggy-backed"));

        assertThat(delivered)
                .as("both frames are in the decoder's cumulation before either is dispatched, so a "
                        + "check made one read later than the handover would see nothing and this "
                        + "second packet would arrive in the phase the connection has moved into")
                .containsExactly("switch", "piggy-backed");
        assertThat(channel.isOpen()).isTrue();
        channel.finishAndReleaseAll();
    }

    @Test
    void aHandoverWithAnEmptyCumulationLeavesTheConnectionOpenAndRaisesNothing() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final List<String> delivered = new ArrayList<>();
        final ChannelHandler protector = new ChannelInboundHandlerAdapter();
        install(channel, delivered, handover -> PLAY.equals(handover.entering()) ? protector : null);

        assertThatCode(() -> channel.writeInbound(oneFlush(channel, "switch")))
                .as("the peer sent the packet the handover is bound to and waited")
                .doesNotThrowAnyException();
        assertThat(channel.isOpen()).isTrue();
        assertThat(channel.pipeline().get(PipelineSlots.ENCRYPTION_HANDOVER)).isSameAs(protector);

        channel.writeInbound(oneFlush(channel, "after-the-switch"));

        assertThat(delivered)
                .as("the connection carries on reading and the phase it moved into takes its packets")
                .containsExactly("switch", "after-the-switch");
        assertThat(channel.isOpen()).isTrue();
        channel.finishAndReleaseAll();
    }

    private static CryptoStage handingOverIntoPlay() {
        final ChannelHandler protector = new ChannelInboundHandlerAdapter();
        return handover -> PLAY.equals(handover.entering()) ? protector : null;
    }

    private static void install(final @NotNull EmbeddedChannel channel,
                                final @NotNull List<String> delivered,
                                final @NotNull CryptoStage stage) {
        ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH)
                .install(channel, (phase, connection) -> HANDSHAKE.equals(phase)
                        ? new Switcher(channel, connection, stage, delivered)
                        : new Recorder(delivered));
    }

    // Both phases register the same packet, so the frame behind the switch packet is one the
    // connection would genuinely deliver if it were ever dispatched. A phase that registered nothing
    // would close on it whatever the handover did, and the test could not tell the two apart.
    private static Protocol protocol() {
        return new PacketRegistry()
                .declarePhase(HANDSHAKE)
                .declarePhase(PLAY)
                .declareInitialPhase(HANDSHAKE)
                .declareTransition(HANDSHAKE, PLAY)
                .register(HANDSHAKE, PacketDirection.TO_ACCEPTOR, HELLO_ID,
                        Hello.class, HelloListener.class, new HelloCodec())
                .register(PLAY, PacketDirection.TO_ACCEPTOR, HELLO_ID,
                        Hello.class, HelloListener.class, new HelloCodec())
                .build();
    }

    // One writeInbound of one buffer is one channelRead, which is what a peer that does not wait
    // produces: ByteToMessageDecoder cumulates every frame in it before it dispatches the first.
    // Allocated through the channel so Netty's leak detector watches it.
    private static ByteBuf oneFlush(final @NotNull EmbeddedChannel channel, final String... names) {
        final ByteArrayOutputStream stream = new ByteArrayOutputStream();
        for (final String name : names) {
            stream.writeBytes(framed(helloBody(name)));
        }
        final byte[] bytes = stream.toByteArray();
        return channel.alloc().buffer(bytes.length).writeBytes(bytes);
    }

    private static byte[] helloBody(final @NotNull String name) {
        final ByteBuf scratch = Unpooled.buffer();
        try {
            final PacketBuffer buffer = PacketBuffer.wrapping(scratch);
            buffer.writeVarInt(HELLO_ID);
            buffer.writeString(name);
            final byte[] body = new byte[scratch.readableBytes()];
            scratch.readBytes(body);
            return body;
        } finally {
            scratch.release();
        }
    }

    private static byte[] framed(final byte[] payload) {
        final ByteArrayOutputStream frame = new ByteArrayOutputStream();
        frame.writeBytes(varIntOf(payload.length));
        frame.writeBytes(payload);
        return frame.toByteArray();
    }

    private static byte[] varIntOf(final int value) {
        final ByteArrayOutputStream encoded = new ByteArrayOutputStream();
        int remaining = value;
        while ((remaining & ~0x7F) != 0) {
            encoded.write((remaining & 0x7F) | 0x80);
            remaining >>>= 7;
        }
        encoded.write(remaining);
        return encoded.toByteArray();
    }

    interface HelloListener extends PacketListener {

        void onHello(Hello packet);
    }

    record Hello(String name) implements Packet<HelloListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            buffer.writeString(this.name);
        }

        @Override
        public void handle(final @NotNull HelloListener listener) {
            listener.onHello(this);
        }
    }

    static final class HelloCodec implements Codec<Hello> {

        @Override
        public @NotNull Hello decode(final @NotNull PacketBuffer buffer) {
            return new Hello(buffer.readString(LARGEST_NAME));
        }

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Hello value) {
            buffer.writeString(value.name());
        }
    }

    static final class Recorder implements HelloListener {

        private final List<String> delivered;

        Recorder(final @NotNull List<String> delivered) {
            this.delivered = delivered;
        }

        @Override
        public void onHello(final Hello packet) {
            this.delivered.add(packet.name());
        }
    }

    // The documented order for a late handover: hand over on the packet the switch is bound to, then
    // move the connection. Both run from inside the dispatch of that packet, which is exactly where
    // the frame behind it is still sitting undecoded in the decoder's cumulation.
    static final class Switcher implements HelloListener {

        private final EmbeddedChannel channel;

        private final Connection connection;

        private final CryptoStage stage;

        private final List<String> delivered;

        Switcher(final @NotNull EmbeddedChannel channel,
                 final @NotNull Connection connection,
                 final @NotNull CryptoStage stage,
                 final @NotNull List<String> delivered) {
            this.channel = channel;
            this.connection = connection;
            this.stage = stage;
            this.delivered = delivered;
        }

        @Override
        public void onHello(final Hello packet) {
            this.delivered.add(packet.name());
            CryptoInstaller.handOverBeforeEntering(this.channel, this.connection, PLAY, this.stage, ROLE);
            this.connection.enterPhase(PLAY);
        }
    }
}
