package de.splatgames.aether.connex;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import io.netty.bootstrap.Bootstrap;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.DuplexChannel;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A packet sent right before {@link Connection#close()} reaches a peer that reads, also while that
 * peer keeps sending.
 *
 * <p>The peer is a plain Netty server that floods the connection with packets and collects what
 * arrives. It reads nothing until the closing end has acted on its close - closed the socket, or shut
 * its output down - which makes the window the bug needs certain instead of likely: before close shut
 * the output down and read what the peer still sent, the socket was closed with the peer's bytes
 * unread, the operating system answered with a reset, and the peer's system threw away the packet it
 * had already received but not yet read.
 */
class CloseWhileThePeerIsSendingTest {

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final int CONNECTIONS = 20;

    private static final int WAIT_SECONDS = 60;

    /**
     * One frame of {@link Reading}: length 1, packet id 2, no payload.
     */
    private static final byte[] READING = {1, 2};

    /**
     * Frames of {@link ReadingStored} (length 1, packet id 1), many to a buffer.
     */
    private static final ByteBuf FLOOD = Unpooled.unreleasableBuffer(Unpooled.directBuffer(16 * 1024)
            .writeBytes(repeated(new byte[] {1, 1}, 8 * 1024)));

    private EventLoopGroup collectorLoops;

    private EventLoopGroup stationLoops;

    @BeforeEach
    void startLoops() {
        this.collectorLoops = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
        this.stationLoops = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
    }

    @AfterEach
    void stopLoops() throws InterruptedException {
        this.collectorLoops.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS).await(WAIT_SECONDS, TimeUnit.SECONDS);
        this.stationLoops.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS).await(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    @Test
    void theLastPacketSentBeforeCloseReachesAPeerThatIsStillSending() throws Exception {
        int lost = 0;
        for (int i = 0; i < CONNECTIONS; i++) {
            final Flooder collector = new Flooder();
            final Channel listening = new ServerBootstrap()
                    .group(this.collectorLoops)
                    .channel(NioServerSocketChannel.class)
                    .childOption(ChannelOption.AUTO_READ, false)
                    .childHandler(new ChannelInitializer<SocketChannel>() {
                        @Override
                        protected void initChannel(final @NotNull SocketChannel accepted) {
                            accepted.pipeline().addLast(collector);
                        }
                    })
                    .bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0))
                    .sync()
                    .channel();
            try {
                final Channel socket = new Bootstrap()
                        .group(this.stationLoops)
                        .channel(NioSocketChannel.class)
                        .option(ChannelOption.AUTO_READ, false)
                        .handler(new ChannelInboundHandlerAdapter())
                        .connect(listening.localAddress())
                        .sync()
                        .channel();
                final ConnexChannel connex = ConnexChannel.forProtocol(protocol(), PacketDirection.TO_INITIATOR, 64);
                final Connection station = socket.eventLoop().submit(() -> {
                    final Connection installed = connex.install(socket, (phase, connection) -> (Listener) packet -> {
                        if (packet instanceof ReadingStored) {
                            collector.storedReceived.complete(null);
                        }
                    });
                    socket.config().setAutoRead(true);
                    return installed;
                }).get(WAIT_SECONDS, TimeUnit.SECONDS);
                collector.storedReceived.get(WAIT_SECONDS, TimeUnit.SECONDS);
                station.send(new Reading());
                station.close();
                awaitTheCloseToBeActedOn((DuplexChannel) socket);
                collector.startReading();
                if (!collector.readingArrived.get(WAIT_SECONDS, TimeUnit.SECONDS)) {
                    lost++;
                }
                assertThat(socket.closeFuture().await(WAIT_SECONDS, TimeUnit.SECONDS))
                        .as("the station's connection ends")
                        .isTrue();
            } finally {
                listening.close().sync();
            }
        }
        assertThat(lost)
                .as("the reading had left before close, and the collector reads everything it is sent, "
                        + "so no connection loses it")
                .isZero();
    }

    /**
     * Waits, on the station's own event loop, until its close has been acted on: the socket closed,
     * or its output shut down.
     */
    private static void awaitTheCloseToBeActedOn(final @NotNull DuplexChannel socket) throws Exception {
        final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
        while (!socket.eventLoop().submit(() -> !socket.isActive() || socket.isOutputShutdown())
                .get(WAIT_SECONDS, TimeUnit.SECONDS)) {
            assertThat(System.nanoTime()).as("the close was acted on in time").isLessThan(deadline);
        }
    }

    /**
     * The collector: sends packets for as long as the connection lasts, reads nothing until it is
     * told to, and then records whether the reading arrived by the time the connection ended.
     */
    private static final class Flooder extends ChannelInboundHandlerAdapter {

        final CompletableFuture<Void> storedReceived = new CompletableFuture<>();

        final CompletableFuture<Boolean> readingArrived = new CompletableFuture<>();

        private volatile Channel accepted;

        private int matched;

        void startReading() {
            final Channel channel = this.accepted;
            channel.eventLoop().execute(() -> channel.config().setAutoRead(true));
        }

        @Override
        public void channelActive(final ChannelHandlerContext ctx) {
            this.accepted = ctx.channel();
            flood(ctx);
            ctx.fireChannelActive();
        }

        // One buffer per round of the event loop, so that the loop keeps doing its other work.
        private static void flood(final ChannelHandlerContext ctx) {
            if (!ctx.channel().isActive()) {
                return;
            }
            ctx.writeAndFlush(FLOOD.duplicate()).addListener(written -> {
                if (written.isSuccess()) {
                    ctx.executor().execute(() -> flood(ctx));
                }
            });
        }

        @Override
        public void channelRead(final ChannelHandlerContext ctx, final Object message) {
            final ByteBuf bytes = (ByteBuf) message;
            try {
                while (bytes.isReadable() && this.matched < READING.length) {
                    if (bytes.readByte() == READING[this.matched]) {
                        this.matched++;
                    } else {
                        this.matched = 0;
                    }
                }
            } finally {
                bytes.release();
            }
            if (this.matched == READING.length) {
                this.readingArrived.complete(true);
            }
        }

        @Override
        public void exceptionCaught(final ChannelHandlerContext ctx, final Throwable cause) {
            if (!(cause instanceof IOException)) {
                this.readingArrived.completeExceptionally(cause);
            }
            ctx.close();
        }

        @Override
        public void channelInactive(final ChannelHandlerContext ctx) {
            this.readingArrived.complete(this.matched == READING.length);
            ctx.fireChannelInactive();
        }
    }

    private static byte[] repeated(final byte[] unit, final int times) {
        final byte[] out = new byte[unit.length * times];
        for (int i = 0; i < times; i++) {
            System.arraycopy(unit, 0, out, i * unit.length, unit.length);
        }
        return out;
    }

    private static Protocol protocol() {
        return new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 2, Reading.class, Listener.class, Reading.CODEC)
                .register(LOGIN, PacketDirection.TO_INITIATOR, 1, ReadingStored.class, Listener.class,
                        ReadingStored.CODEC)
                .build();
    }

    interface Listener extends PacketListener {

        void on(Packet<?> packet);
    }

    record Reading() implements Packet<Listener> {

        static final Codec<Reading> CODEC = Codec.decoding(Reading.class, in -> new Reading());

        @Override
        public void write(final @NotNull PacketBuffer out) {
        }

        @Override
        public void handle(final @NotNull Listener listener) {
            listener.on(this);
        }
    }

    record ReadingStored() implements Packet<Listener> {

        static final Codec<ReadingStored> CODEC = Codec.decoding(ReadingStored.class, in -> new ReadingStored());

        @Override
        public void write(final @NotNull PacketBuffer out) {
        }

        @Override
        public void handle(final @NotNull Listener listener) {
            listener.on(this);
        }
    }
}
