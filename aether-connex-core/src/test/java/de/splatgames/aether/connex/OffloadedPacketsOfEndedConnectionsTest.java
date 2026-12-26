package de.splatgames.aether.connex;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.connection.ListenerFactory;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.DispatchMode;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseAttributes;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.util.NettyRuntime;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Packets of an offloaded phase over real loopback connections: those of connections that have
 * ended are not handed to the listener, and large packets are bounded by their bytes.
 *
 * <p>The listener waits on a latch the test opens, standing in for a look-up that takes its time.
 * Nothing here waits for a duration: the test waits for the server to have seen every close, then
 * opens the latch and waits for the offload pool to finish everything it was handed.
 */
@Timeout(value = 120, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class OffloadedPacketsOfEndedConnectionsTest {

    private static final InetSocketAddress ANY_PORT = new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final int BLOB_ID = 0x00;

    private static final int MAX_FRAME_LENGTH = 65_536;

    private static final int SHORT_CONNECTIONS = 300;

    private static final int WAIT_SECONDS = 60;

    @Test
    void manyShortConnectionsWithOneLoginEachDoNotReachTheListenerOnceTheyHaveGone() throws Exception {
        final CountDownLatch lookUpsMayFinish = new CountDownLatch(1);
        final CountDownLatch everyCloseSeen = new CountDownLatch(SHORT_CONNECTIONS);
        final AtomicInteger lookUps = new AtomicInteger();
        final AtomicInteger lookUpsForConnectionsAlreadyGone = new AtomicInteger();
        final Server server = new Server(offloadedProtocol(PhaseAttributes.defaults()), (phase, connection) -> {
            final AtomicBoolean gone = new AtomicBoolean();
            connection.onClose(closed -> {
                gone.set(true);
                everyCloseSeen.countDown();
            });
            return (BlobListener) blob -> {
                lookUps.incrementAndGet();
                if (gone.get()) {
                    lookUpsForConnectionsAlreadyGone.incrementAndGet();
                }
                await(lookUpsMayFinish);
            };
        });
        try (server) {
            final byte[] login = frame(19);
            for (int connection = 0; connection < SHORT_CONNECTIONS; connection++) {
                try (Socket socket = new Socket()) {
                    socket.connect(server.address(), WAIT_SECONDS * 1000);
                    socket.getOutputStream().write(login);
                }
            }
            assertThat(everyCloseSeen.await(WAIT_SECONDS, TimeUnit.SECONDS))
                    .as("the server has seen every short connection end")
                    .isTrue();

            lookUpsMayFinish.countDown();
            server.finishOffloadedWork();

            assertThat(lookUpsForConnectionsAlreadyGone.get())
                    .as("no look-up starts for a connection that has already ended")
                    .isZero();
            assertThat(lookUps.get())
                    .as("only the look-ups already running when their connections ended were made, "
                            + "at most one on each offload thread")
                    .isLessThanOrEqualTo(NettyRuntime.availableProcessors() * 2);
        }
    }

    @RepeatedTest(20)
    void aListenerOfAnOffloadedPhaseThatClosesHearsNoneOfThePacketsThatCameWithTheOneItClosedOn()
            throws Exception {
        final AtomicInteger lookUps = new AtomicInteger();
        final CountDownLatch closed = new CountDownLatch(1);
        final Server server = new Server(offloadedProtocol(PhaseAttributes.defaults()), (phase, connection) -> {
            connection.onClose(gone -> closed.countDown());
            return (BlobListener) blob -> {
                lookUps.incrementAndGet();
                connection.close();
            };
        });
        try (server; Socket socket = new Socket()) {
            socket.connect(server.address(), WAIT_SECONDS * 1000);
            final byte[] login = frame(19);
            final byte[] sixInOneWrite = new byte[login.length * 6];
            for (int copy = 0; copy < 6; copy++) {
                System.arraycopy(login, 0, sixInOneWrite, copy * login.length, login.length);
            }
            socket.getOutputStream().write(sixInOneWrite);
            assertThat(closed.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();

            server.finishOffloadedWork();

            assertThat(lookUps.get()).as("the first login, and none after the close it caused").isEqualTo(1);
        }
    }

    @Test
    void aPhaseThatAsksForDeliveryAfterCloseHandsEveryLoginToTheListener() throws Exception {
        final CountDownLatch lookUpsMayFinish = new CountDownLatch(1);
        final CountDownLatch everyCloseSeen = new CountDownLatch(20);
        final AtomicInteger lookUps = new AtomicInteger();
        final Server server = new Server(offloadedProtocol(PhaseAttributes.defaults().withDeliveryAfterClose(true)),
                (phase, connection) -> {
                    connection.onClose(closed -> everyCloseSeen.countDown());
                    return (BlobListener) blob -> {
                        lookUps.incrementAndGet();
                        await(lookUpsMayFinish);
                    };
                });
        try (server) {
            final byte[] login = frame(19);
            for (int connection = 0; connection < 20; connection++) {
                try (Socket socket = new Socket()) {
                    socket.connect(server.address(), WAIT_SECONDS * 1000);
                    socket.getOutputStream().write(login);
                }
            }
            assertThat(everyCloseSeen.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();

            lookUpsMayFinish.countDown();
            server.finishOffloadedWork();

            assertThat(lookUps.get()).isEqualTo(20);
        }
    }

    @Test
    void oneConnectionSendingLargePacketsToAWaitingListenerIsClosedWithAC4013ByTheirBytes() throws Exception {
        final CountDownLatch lookUpsMayFinish = new CountDownLatch(1);
        final CountDownLatch firstLookUp = new CountDownLatch(1);
        final AtomicInteger lookUps = new AtomicInteger();
        final Server server = new Server(offloadedProtocol(PhaseAttributes.defaults()), (phase, connection) ->
                (BlobListener) blob -> {
                    lookUps.incrementAndGet();
                    firstLookUp.countDown();
                    await(lookUpsMayFinish);
                });
        try (server; Socket socket = new Socket()) {
            socket.connect(server.address(), WAIT_SECONDS * 1000);
            final OutputStream out = socket.getOutputStream();
            out.write(frame(60_000));
            assertThat(firstLookUp.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
            final Thread writer = new Thread(() -> {
                final byte[] large = frame(60_000);
                try {
                    // Two hundred packets, twelve megabytes: far below 8,192 packets, far above
                    // one mebibyte.
                    for (int packet = 0; packet < 200; packet++) {
                        out.write(large);
                    }
                } catch (final IOException closedByTheServer) {
                    // The server has closed the connection; nothing more is written.
                }
            }, "writing-large-packets");
            writer.start();

            final Throwable refusal = server.failure.get(WAIT_SECONDS, TimeUnit.SECONDS);

            assertThat(refusal).isInstanceOfSatisfying(ProtocolViolationException.class,
                    violation -> assertThat(violation.code()).isEqualTo(Diagnostics.OFFLOAD_BACKLOG_TOO_LONG));
            assertThat(refusal).hasMessageContaining("bytes");
            socket.close();
            writer.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
            lookUpsMayFinish.countDown();
            server.finishOffloadedWork();
            assertThat(lookUps.get())
                    .as("the packets that waited when the connection was refused are not handled")
                    .isEqualTo(1);
        } finally {
            lookUpsMayFinish.countDown();
        }
    }

    private static void await(final @NotNull CountDownLatch latch) {
        try {
            if (!latch.await(WAIT_SECONDS, TimeUnit.SECONDS)) {
                throw new IllegalStateException("The look-up was never allowed to finish.");
            }
        } catch (final InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("The look-up was interrupted.", interrupted);
        }
    }

    private static @NotNull Protocol offloadedProtocol(final @NotNull PhaseAttributes attributes) {
        return new PacketRegistry()
                .declarePhase(LOGIN, attributes.withDispatchMode(DispatchMode.ORDERED_OFFLOAD))
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, BLOB_ID, Blob.class, BlobListener.class, new BlobCodec())
                .build();
    }

    // The length prefix, a VarInt, and the packet: its id and the blob with its own length.
    private static byte @NotNull [] frame(final int size) {
        final ByteBuf body = Unpooled.buffer();
        final ByteBuf whole = Unpooled.buffer();
        try {
            final PacketBuffer packet = PacketBuffer.wrapping(body);
            packet.writeVarInt(BLOB_ID);
            packet.writeByteArray(new byte[size]);
            PacketBuffer.wrapping(whole).writeVarInt(body.readableBytes());
            whole.writeBytes(body);
            final byte[] bytes = new byte[whole.readableBytes()];
            whole.readBytes(bytes);
            return bytes;
        } finally {
            body.release();
            whole.release();
        }
    }

    // A server built from a ConnexChannel of its own, so that the test can wait for the offload
    // pool to finish everything it was handed.
    private static final class Server implements AutoCloseable {

        private final ConnexChannel connex;

        private final MultiThreadIoEventLoopGroup group = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());

        private final Channel listening;

        private final CompletableFuture<Throwable> failure = new CompletableFuture<>();

        private Server(final @NotNull Protocol protocol, final @NotNull ListenerFactory listeners)
                throws InterruptedException {
            this.connex = ConnexChannel.forProtocol(protocol, PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
            this.listening = new ServerBootstrap().group(this.group).channel(NioServerSocketChannel.class)
                    .childHandler(new ChannelInitializer<>() {
                        @Override
                        protected void initChannel(final @NotNull Channel channel) {
                            Server.this.connex.install(channel, listeners);
                            channel.pipeline().addLast(new ChannelInboundHandlerAdapter() {
                                @Override
                                public void exceptionCaught(final ChannelHandlerContext context,
                                                            final Throwable cause) {
                                    Server.this.failure.complete(cause);
                                }
                            });
                        }
                    })
                    .bind(ANY_PORT).sync().channel();
        }

        private @NotNull InetSocketAddress address() {
            return (InetSocketAddress) this.listening.localAddress();
        }

        private void finishOffloadedWork() throws InterruptedException {
            assertThat(this.connex.shutdownOffloadedDelivery().await(WAIT_SECONDS, TimeUnit.SECONDS))
                    .as("the offload pool finished everything it was handed")
                    .isTrue();
        }

        @Override
        public void close() throws InterruptedException {
            this.listening.close().sync();
            this.group.shutdownGracefully(0, WAIT_SECONDS, TimeUnit.SECONDS).sync();
            this.connex.shutdownOffloadedDelivery().await(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    interface BlobListener extends PacketListener {

        void onBlob(Blob blob);
    }

    record Blob(byte @NotNull [] content) implements Packet<BlobListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            buffer.writeByteArray(this.content);
        }

        @Override
        public void handle(final @NotNull BlobListener listener) {
            listener.onBlob(this);
        }
    }

    record BlobCodec() implements Codec<Blob> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Blob value) {
            value.write(buffer);
        }

        @Override
        public @NotNull Blob decode(final @NotNull PacketBuffer buffer) {
            return new Blob(buffer.readByteArray(MAX_FRAME_LENGTH));
        }
    }
}
