package de.splatgames.aether.connex;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.core.internal.logging.RecordedLogs;
import de.splatgames.aether.connex.transport.TransportDriver;
import de.splatgames.aether.connex.transport.Transports;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.slf4j.event.Level;

import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;

// A packet the phase does not allow ends the connection, as intended. What that leaves in the log is
// one line from this framework - the code, the remote address and the phase - and not Netty's
// warning that an exception reached the tail of the pipeline, with its stack trace. Real loopback
// connections, because an EmbeddedChannel's tail logs nothing and keeps the failure for the test.
class ARefusedPacketIsLoggedAsOneLineTest {

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final int HELLO_ID = 0x00;

    private static final int REGISTERED_NOWHERE = 0x2A;

    private static final int MAX_FRAME_LENGTH = 1024;

    private static final int LARGEST_NAME = 64;

    private static final int WAIT_SECONDS = 60;

    private static final String PROJECT_LOGGERS = "de.splatgames.aether.connex";

    private static final String NETTY_TAIL = "reached at the tail of the pipeline";

    @Test
    void aPacketThePhaseDoesNotAllowLeavesOneLineWithItsCodeTheRemoteAddressAndThePhase() throws Exception {
        final Outcome outcome = refuse(new byte[] {1, REGISTERED_NOWHERE}, Level.INFO, pipeline -> { });

        assertThat(outcome.linesNaming(Diagnostics.PACKET_NOT_REGISTERED_IN_PHASE.id()))
                .as("one line for the one refused packet")
                .singleElement()
                .satisfies(line -> {
                    assertThat(line.level()).isEqualTo(Level.INFO);
                    assertThat(line.message())
                            .startsWith(Diagnostics.PACKET_NOT_REGISTERED_IN_PHASE.id())
                            .contains(":" + outcome.clientPort())
                            .contains("phase login")
                            .doesNotContain("\n");
                    assertThat(line.thrown()).as("no stack trace at that level").isNull();
                });
        assertThat(outcome.uncoveredWarnings())
                .as("Netty's warning for an exception nobody handled is not written for a violation")
                .doesNotContain(NETTY_TAIL)
                .doesNotContain(ProtocolViolationException.class.getName());
    }

    @Test
    void aViolationOfTheFramingWithNoPacketIdNamesThePhaseTheConnectionIsIn() throws Exception {
        // A length prefix of 2097151, past this connection's limit of 1024.
        final Outcome outcome = refuse(new byte[] {(byte) 0xFF, (byte) 0xFF, 0x7F}, Level.INFO, pipeline -> { });

        assertThat(outcome.linesNaming(Diagnostics.FRAME_LENGTH_EXCEEDS_LIMIT.id()))
                .singleElement()
                .satisfies(line -> assertThat(line.message())
                        .startsWith(Diagnostics.FRAME_LENGTH_EXCEEDS_LIMIT.id())
                        .contains(":" + outcome.clientPort())
                        .contains("phase login"));
        assertThat(outcome.uncoveredWarnings()).doesNotContain(NETTY_TAIL);
    }

    @Test
    void theStackTraceIsAttachedOnlyWhenTheLoggerIsAtDebug() throws Exception {
        final Outcome outcome = refuse(new byte[] {1, REGISTERED_NOWHERE}, Level.DEBUG, pipeline -> { });

        assertThat(outcome.linesNaming(Diagnostics.PACKET_NOT_REGISTERED_IN_PHASE.id()))
                .singleElement()
                .satisfies(line -> assertThat(line.thrown()).isInstanceOf(ProtocolViolationException.class));
    }

    @Test
    void aHandlerOfTheApplicationBehindTheDispatcherIsStillHandedTheViolation() throws Exception {
        final AtomicReference<Throwable> seen = new AtomicReference<>();
        final Outcome outcome = refuse(new byte[] {1, REGISTERED_NOWHERE}, Level.INFO,
                pipeline -> pipeline.addLast(PipelineSlots.userSlot("behind"), new ChannelInboundHandlerAdapter() {
                    @Override
                    public void exceptionCaught(final ChannelHandlerContext ctx, final Throwable cause) {
                        seen.set(cause);
                    }
                }));

        assertThat(seen.get())
                .as("the handler behind the dispatcher decides what a violation is worth, as before")
                .isInstanceOf(ProtocolViolationException.class);
        assertThat(outcome.linesNaming(Diagnostics.PACKET_NOT_REGISTERED_IN_PHASE.id()))
                .as("the line is written only where nothing behind the dispatcher takes the violation")
                .isEmpty();
    }

    @Test
    void aFailureThatIsNotAViolationStillReachesTheTailOfThePipeline() throws Exception {
        // The control: a listener that throws is a defect in the application, and it still reaches
        // Netty's tail. This is also what shows that the warnings this class reads are seen at all.
        final Outcome outcome = refuse(new byte[] {2, HELLO_ID, 0}, Level.INFO, pipeline -> { });

        assertThat(outcome.uncoveredWarnings())
                .contains(NETTY_TAIL)
                .contains(ThrowingListener.FAILURE);
    }

    private static @NotNull Outcome refuse(final byte @NotNull [] bytes, final @NotNull Level level,
                                           final @NotNull Consumer<ChannelPipeline> afterInstall) throws Exception {
        final ConnexChannel connex =
                ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
        final TransportDriver transport = Transports.select();
        final EventLoopGroup group = new MultiThreadIoEventLoopGroup(1, transport.ioHandlerFactory());
        final CountDownLatch closed = new CountDownLatch(1);
        try {
            final Channel listening = new ServerBootstrap()
                    .group(group)
                    .channel(transport.serverChannelType())
                    .childHandler(new ChannelInitializer<Channel>() {
                        @Override
                        protected void initChannel(final Channel accepted) {
                            final Connection connection =
                                    connex.install(accepted, (phase, established) -> new ThrowingListener());
                            connection.onClose(gone -> closed.countDown());
                            afterInstall.accept(accepted.pipeline());
                        }
                    })
                    .bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0))
                    .sync()
                    .channel();
            final AtomicReference<List<RecordedLogs.Line>> lines = new AtomicReference<>();
            final int[] clientPort = new int[1];
            final String warnings;
            try (RecordedLogs capture = RecordedLogs.capturing(PROJECT_LOGGERS, level)) {
                warnings = RecordedLogs.uncoveredWarningsWhile(() -> {
                    try (Socket client = new Socket()) {
                        client.connect(listening.localAddress());
                        clientPort[0] = client.getLocalPort();
                        final OutputStream out = client.getOutputStream();
                        out.write(bytes);
                        out.flush();
                        assertThat(closed.await(WAIT_SECONDS, TimeUnit.SECONDS))
                                .as("the server closed the connection over what the client sent")
                                .isTrue();
                    }
                });
                lines.set(capture.lines());
            } finally {
                listening.close().sync();
            }
            return new Outcome(lines.get(), warnings, clientPort[0]);
        } finally {
            group.shutdownGracefully(0, WAIT_SECONDS, TimeUnit.SECONDS).sync();
        }
    }

    private static @NotNull Protocol protocol() {
        return new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, HELLO_ID, Hello.class, HelloListener.class,
                        new HelloCodec())
                .build();
    }

    private record Outcome(@NotNull List<RecordedLogs.Line> lines, @NotNull String uncoveredWarnings,
                           int clientPort) {

        @NotNull List<RecordedLogs.Line> linesNaming(final @NotNull String code) {
            return this.lines.stream().filter(line -> line.message().contains(code)).toList();
        }
    }

    interface HelloListener extends PacketListener {

        void onHello(@NotNull Hello packet);
    }

    record Hello(@NotNull String name) implements Packet<HelloListener> {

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

    static final class ThrowingListener implements HelloListener {

        static final String FAILURE = "a listener of the application failed";

        @Override
        public void onHello(final @NotNull Hello packet) {
            throw new IllegalStateException(FAILURE);
        }
    }
}
