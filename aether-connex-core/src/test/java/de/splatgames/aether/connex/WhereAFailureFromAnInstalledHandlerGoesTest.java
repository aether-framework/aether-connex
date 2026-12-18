package de.splatgames.aether.connex;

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
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.util.ReferenceCountUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

class WhereAFailureFromAnInstalledHandlerGoesTest {

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final int HELLO_ID = 0x00;

    private static final int MAX_FRAME_LENGTH = 1024;

    private static final int LARGEST_NAME = 64;

    private static final String PROBE = "a-handler-behind-the-installed-one";

    @Test
    void aFailureFromAnInstalledHandlerReachesWhateverSitsBehindIt() {
        final List<String> seen = new ArrayList<>();
        final EmbeddedChannel channel = new EmbeddedChannel();
        acceptorSide().install(channel, (phase, connection) -> new Deaf());
        installAtTheHandoverSlot(channel, seen, false);

        catchThrowable(() -> channel.writeInbound(Unpooled.directBuffer().writeByte(1)));
        channel.runPendingTasks();

        assertThat(seen)
                .as("the ordinary Netty path, pinned as the control for the test below: a handler that "
                        + "throws has its own exceptionCaught run, which passes the failure on towards "
                        + "the tail and past everything this framework installed behind it")
                .containsExactly(PROBE);
        channel.finishAndReleaseAll();
    }

    @Test
    void closingTheChannelAsItFailsDoesNotStopTheFailureTraveling() {
        final List<String> seen = new ArrayList<>();
        final EmbeddedChannel channel = new EmbeddedChannel();
        acceptorSide().install(channel, (phase, connection) -> new Deaf());
        installAtTheHandoverSlot(channel, seen, true);

        catchThrowable(() -> channel.writeInbound(Unpooled.directBuffer().writeByte(1)));
        channel.runPendingTasks();

        // This is the shape a protecting handler actually fails in - SslHandler ends the channel as it
        // refuses a first read that is not a record - and it is here because the opposite was believed
        // for a while: that the close tore the pipeline down first and left nothing to observe the
        // failure. It does not. The close is deferred to the event loop, every handler is still in
        // place when the failure travels, and a handler behind the failing one is invoked exactly as
        // it is above. Not translating an installed handler's failure is therefore a decision this
        // framework makes, not something the pipeline forced on it.
        assertThat(seen)
                .as("a failing handler that also closes the channel is observed by what sits behind it "
                        + "just as one that only fails is")
                .containsExactly(PROBE);
        channel.finishAndReleaseAll();
    }

    @Test
    void whatTravelsIsTheInstalledHandlersOwnFailureAndNotOneOfThisFrameworksOwnFamilies() {
        final List<String> seen = new ArrayList<>();
        final List<String> closed = new ArrayList<>();
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Connection connection = acceptorSide().install(channel, (phase, established) -> new Deaf());
        connection.onClose(ended -> closed.add(ended.phase().name()));
        installAtTheHandoverSlot(channel, seen, true);

        final Throwable failure = catchThrowable(() -> channel.writeInbound(Unpooled.directBuffer().writeByte(1)));
        channel.runPendingTasks();

        assertThat(failure)
                .as("what the installed handler raised arrives with the type it raised it as; a "
                        + "framework that rewrote it into a violation of its own would be asserting "
                        + "something about bytes it never read")
                .isInstanceOf(IllegalStateException.class)
                .isNotInstanceOf(ProtocolViolationException.class);
        assertThat(closed)
                .as("and the connection ends, which is the event an application registers for when it "
                        + "wants to know that a handler this framework installed for it gave up")
                .containsExactly(LOGIN.name());
        channel.finishAndReleaseAll();
    }

    private static void installAtTheHandoverSlot(final @NotNull EmbeddedChannel channel,
                                                 final @NotNull List<String> seen,
                                                 final boolean closing) {
        channel.pipeline().addFirst(PipelineSlots.ENCRYPTION_HANDOVER, new FailsOnTheFirstRead(closing));
        channel.pipeline().addAfter(PipelineSlots.ENCRYPTION_HANDOVER, PipelineSlots.userSlot(PROBE),
                new RecordsWhatReachesIt(seen));
    }

    private static ConnexChannel acceptorSide() {
        return ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
    }

    private static Protocol protocol() {
        return new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, HELLO_ID,
                        Hello.class, HelloListener.class, new HelloCodec())
                .build();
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

    record HelloCodec() implements Codec<Hello> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Hello value) {
            value.write(buffer);
        }

        @Override
        public @NotNull Hello decode(final @NotNull PacketBuffer buffer) {
            return new Hello(buffer.readString(LARGEST_NAME));
        }
    }

    private static final class Deaf implements HelloListener {

        @Override
        public void onHello(final Hello packet) {
        }
    }

    // Stands in for whatever a CryptoStage installed: it is this framework that put it in the
    // pipeline, and what it does with a read it refuses is its own business rather than ours.
    private static final class FailsOnTheFirstRead extends ChannelInboundHandlerAdapter {

        private final boolean closing;

        private FailsOnTheFirstRead(final boolean closing) {
            this.closing = closing;
        }

        @Override
        public void channelRead(final @NotNull ChannelHandlerContext ctx, final @NotNull Object msg) {
            ReferenceCountUtil.release(msg);
            if (this.closing) {
                ctx.close();
            }
            throw new IllegalStateException("This read is not something this handler can account for.");
        }
    }

    private static final class RecordsWhatReachesIt extends ChannelInboundHandlerAdapter {

        private final List<String> seen;

        private RecordsWhatReachesIt(final @NotNull List<String> seen) {
            this.seen = seen;
        }

        @Override
        public void exceptionCaught(final @NotNull ChannelHandlerContext ctx, final @NotNull Throwable cause) {
            this.seen.add(PROBE);
            ctx.fireExceptionCaught(cause);
        }
    }
}
