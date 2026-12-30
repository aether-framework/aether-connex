package de.splatgames.aether.connex.crypto;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.connection.ListenerFactory;
import de.splatgames.aether.connex.api.protocol.DispatchMode;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseAttributes;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.protocol.SecurityLevel;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.crypto.CoalescedClientHelloTest.Hello;
import de.splatgames.aether.connex.crypto.CoalescedClientHelloTest.HelloCodec;
import de.splatgames.aether.connex.crypto.CoalescedClientHelloTest.HelloListener;
import io.netty.bootstrap.Bootstrap;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import io.netty.util.ReferenceCountUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What becomes of the packets that wait for the offload thread behind a listener that asks for a phase
 * that holds frames back, when no handover refuses them.
 *
 * <p>HELLO is offloaded and holds nothing back, LOGIN is a plaintext phase with a declared transition
 * into the encrypted PLAY. The listener of the packet named "switch" asks for LOGIN with
 * {@code requestPhase} and queues no handover.
 */
@Timeout(value = 120, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class PacketsBehindARequestedMoveSocketTest {

    private static final PhaseId HELLO = PhaseId.of("hello");

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final PhaseId PLAY = PhaseId.of("play");

    private static final int ID = 0x00;

    private static final int WAIT = 30;

    private static final int TRIALS = 20;

    private EventLoopGroup loops;

    @BeforeEach
    void start() {
        this.loops = new MultiThreadIoEventLoopGroup(2, NioIoHandler.newFactory());
    }

    @AfterEach
    void stop() throws Exception {
        this.loops.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS).await(WAIT, TimeUnit.SECONDS);
    }

    private record Ends(@NotNull Channel listening, @NotNull Channel peer, @NotNull Channel acceptor) {

        private void close() throws Exception {
            this.peer.close().sync();
            this.acceptor.close().sync();
            this.listening.close().sync();
        }
    }

    private @NotNull Ends connect(final @NotNull ConnexChannel connex,
                                  final @NotNull Arrived arrived,
                                  final @NotNull Function<Channel, ListenerFactory> factory) throws Exception {
        final CompletableFuture<Channel> acceptorEnd = new CompletableFuture<>();
        final Channel listening = new ServerBootstrap().group(this.loops).channel(NioServerSocketChannel.class)
                .childHandler(new ChannelInitializer<Channel>() {
                    @Override
                    protected void initChannel(final Channel channel) {
                        connex.install(channel, factory.apply(channel));
                        channel.pipeline().addFirst(arrived);
                        channel.pipeline().addLast(new Closing());
                        acceptorEnd.complete(channel);
                    }
                }).bind(new InetSocketAddress("127.0.0.1", 0)).sync().channel();
        final Channel peer = new Bootstrap().group(this.loops).channel(NioSocketChannel.class)
                .handler(new Closing()).connect(listening.localAddress()).sync().channel();
        return new Ends(listening, peer, acceptorEnd.get(WAIT, TimeUnit.SECONDS));
    }

    /**
     * HELLO declares delivery after close. The peer sends the switch packet and one packet behind it,
     * then closes. The listener of the switch packet asks for LOGIN only after the channel has closed.
     * Nothing makes that move any more, so the packet behind stays a packet of HELLO that waited when
     * the connection ended, and its phase asked for those to be delivered.
     */
    @Test
    void aPacketKeptForDeliveryAfterCloseIsDeliveredWhenTheMoveIsAskedForAfterTheClose() throws Exception {
        final Protocol protocol = new PacketRegistry()
                .declarePhase(HELLO, PhaseAttributes.defaults().withDispatchMode(DispatchMode.ORDERED_OFFLOAD)
                        .withDeliveryAfterClose(true))
                .declarePhase(LOGIN, PhaseAttributes.defaults())
                .declarePhase(PLAY, PhaseAttributes.defaults().withSecurityLevel(SecurityLevel.ENCRYPTED))
                .declareInitialPhase(HELLO)
                .declareTransition(HELLO, LOGIN)
                .declareTransition(LOGIN, PLAY)
                .register(HELLO, PacketDirection.TO_ACCEPTOR, ID, Hello.class, HelloListener.class, new HelloCodec())
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, ID, Hello.class, HelloListener.class, new HelloCodec())
                .register(PLAY, PacketDirection.TO_ACCEPTOR, ID, Hello.class, HelloListener.class, new HelloCodec())
                .build();
        final ConnexChannel connex = ConnexChannel.forProtocol(protocol, PacketDirection.TO_ACCEPTOR, 1024);
        try {
            for (int trial = 0; trial < TRIALS; trial++) {
                final List<String> delivered = new CopyOnWriteArrayList<>();
                final CountDownLatch behindDelivered = new CountDownLatch(1);
                final CountDownLatch listenerDone = new CountDownLatch(1);
                final Ends ends = connect(connex, new Arrived(0), channel -> (phase, connection) -> {
                    if (!HELLO.equals(phase)) {
                        return (HelloListener) packet -> delivered.add(phase.name() + ":" + packet.name());
                    }
                    return (HelloListener) packet -> {
                        if (!"switch".equals(packet.name())) {
                            delivered.add("hello:" + packet.name());
                            behindDelivered.countDown();
                            return;
                        }
                        try {
                            channel.closeFuture().await(WAIT, TimeUnit.SECONDS);
                            connection.requestPhase(LOGIN);
                        } catch (final InterruptedException e) {
                            Thread.currentThread().interrupt();
                        } finally {
                            listenerDone.countDown();
                        }
                    };
                });
                try {
                    ends.peer().writeAndFlush(Unpooled.wrappedBuffer(framed("switch"), framed("behind"))).sync();
                    ends.peer().close().sync();
                    assertThat(listenerDone.await(WAIT, TimeUnit.SECONDS)).isTrue();
                    assertThat(behindDelivered.await(WAIT, TimeUnit.SECONDS))
                            .as("trial %d: the packet behind was delivered after the close, delivered: %s",
                                    trial, delivered)
                            .isTrue();
                    assertThat(delivered).containsExactly("hello:behind");
                } finally {
                    ends.close();
                }
            }
        } finally {
            connex.shutdownOffloadedDelivery().await(WAIT, TimeUnit.SECONDS);
        }
    }

    /**
     * "x" is a packet of HELLO that waits for the offload thread when the move is made, and is taken
     * back. "y" is sent after the move, while the connection does not read: it stays unread, or, if a
     * read was already under way, is held back. When the pause ends, "x" is handed to the offload thread
     * for the listener of HELLO, and "y" is decoded in LOGIN after that. With LOGIN offloaded too, both
     * wait for the same thread, and "x" is handled first. With LOGIN on the event loop, "y" is handled
     * there while "x" may still wait for the offload thread, so both reach their listener and the order
     * between the two threads is not fixed.
     *
     * @param login where the packets of LOGIN are handled
     */
    @ParameterizedTest
    @EnumSource(DispatchMode.class)
    void aPacketTakenBackAndAFrameHeldBackBothReachTheirListeners(final @NotNull DispatchMode login)
            throws Exception {
        final Protocol protocol = new PacketRegistry()
                .declarePhase(HELLO, PhaseAttributes.defaults().withDispatchMode(DispatchMode.ORDERED_OFFLOAD))
                .declarePhase(LOGIN, PhaseAttributes.defaults().withDispatchMode(login))
                .declarePhase(PLAY, PhaseAttributes.defaults().withSecurityLevel(SecurityLevel.ENCRYPTED))
                .declareInitialPhase(HELLO)
                .declareTransition(HELLO, LOGIN)
                .declareTransition(LOGIN, PLAY)
                .register(HELLO, PacketDirection.TO_ACCEPTOR, ID, Hello.class, HelloListener.class, new HelloCodec())
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, ID, Hello.class, HelloListener.class, new HelloCodec())
                .register(PLAY, PacketDirection.TO_ACCEPTOR, ID, Hello.class, HelloListener.class, new HelloCodec())
                .build();
        final ConnexChannel connex = ConnexChannel.forProtocol(protocol, PacketDirection.TO_ACCEPTOR, 1024);
        try {
            for (int trial = 0; trial < TRIALS; trial++) {
                final List<String> delivered = new CopyOnWriteArrayList<>();
                final CountDownLatch both = new CountDownLatch(2);
                final CompletableFuture<Boolean> inListener = new CompletableFuture<>();
                final CountDownLatch xRead = new CountDownLatch(1);
                final CompletableFuture<Boolean> moved = new CompletableFuture<>();
                final CountDownLatch yRead = new CountDownLatch(1);
                final Arrived arrived = new Arrived(framed("switch").length + framed("x").length);
                final Ends ends = connect(connex, arrived, channel -> (phase, connection) -> {
                    if (LOGIN.equals(phase)) {
                        return (HelloListener) packet -> {
                            delivered.add("login:" + packet.name());
                            both.countDown();
                        };
                    }
                    if (PLAY.equals(phase)) {
                        return (HelloListener) packet -> delivered.add("play:" + packet.name());
                    }
                    return (HelloListener) packet -> {
                        if (!"switch".equals(packet.name())) {
                            delivered.add("hello:" + packet.name());
                            both.countDown();
                            return;
                        }
                        try {
                            inListener.complete(true);
                            xRead.await(WAIT, TimeUnit.SECONDS);
                            connection.requestPhase(LOGIN);
                            // Behind the move, which the call above queued on the event loop.
                            channel.eventLoop().submit(() -> { }).get(WAIT, TimeUnit.SECONDS);
                            moved.complete(true);
                            yRead.await(WAIT, TimeUnit.SECONDS);
                        } catch (final Exception e) {
                            throw new IllegalStateException(e);
                        }
                    };
                });
                try {
                    ends.peer().writeAndFlush(Unpooled.wrappedBuffer(framed("switch"))).sync();
                    inListener.get(WAIT, TimeUnit.SECONDS);
                    ends.peer().writeAndFlush(Unpooled.wrappedBuffer(framed("x"))).sync();
                    arrived.await();
                    xRead.countDown();
                    moved.get(WAIT, TimeUnit.SECONDS);
                    ends.peer().writeAndFlush(Unpooled.wrappedBuffer(framed("y"))).sync();
                    yRead.countDown();
                    assertThat(both.await(WAIT, TimeUnit.SECONDS)).as("both delivered: %s", delivered).isTrue();
                    if (login == DispatchMode.ORDERED_OFFLOAD) {
                        assertThat(delivered).as("trial %d", trial).containsExactly("hello:x", "login:y");
                    } else {
                        assertThat(delivered).as("trial %d", trial)
                                .containsExactlyInAnyOrder("hello:x", "login:y");
                    }
                } finally {
                    ends.close();
                }
            }
        } finally {
            connex.shutdownOffloadedDelivery().await(WAIT, TimeUnit.SECONDS);
        }
    }

    /**
     * Tells the test when the acceptor has read a given number of bytes and its pipeline has been
     * through them: the first handler of the pipeline, which counts what it passes on.
     */
    private static final class Arrived extends ChannelInboundHandlerAdapter {

        private final int mark;

        private final CountDownLatch reached = new CountDownLatch(1);

        private int bytes;

        private Arrived(final int mark) {
            this.mark = mark;
        }

        @Override
        public void channelRead(final @NotNull ChannelHandlerContext ctx, final @NotNull Object message) {
            this.bytes += ((ByteBuf) message).readableBytes();
            ctx.fireChannelRead(message);
            // After the framing layer and the dispatcher have had these bytes.
            if (this.bytes >= this.mark) {
                this.reached.countDown();
            }
        }

        private void await() throws InterruptedException {
            assertThat(this.reached.await(WAIT, TimeUnit.SECONDS)).as("the acceptor read the packet").isTrue();
        }
    }

    /** Releases what reaches the end of a pipeline and closes on a failure. */
    private static final class Closing extends ChannelInboundHandlerAdapter {

        @Override
        public void channelRead(final ChannelHandlerContext ctx, final Object message) {
            ReferenceCountUtil.release(message);
        }

        @Override
        public void exceptionCaught(final ChannelHandlerContext ctx, final Throwable cause) {
            ctx.close();
        }
    }

    private static byte @NotNull [] framed(final @NotNull String name) {
        final ByteBuf body = Unpooled.buffer();
        final ByteBuf frame = Unpooled.buffer();
        try {
            PacketBuffer.wrapping(body).writeVarInt(ID);
            PacketBuffer.wrapping(body).writeString(name);
            PacketBuffer.wrapping(frame).writeVarInt(body.readableBytes());
            frame.writeBytes(body);
            final byte[] bytes = new byte[frame.readableBytes()];
            frame.readBytes(bytes);
            return bytes;
        } finally {
            body.release();
            frame.release();
        }
    }
}
