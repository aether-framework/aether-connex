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
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.local.LocalAddress;
import io.netty.channel.local.LocalChannel;
import io.netty.channel.local.LocalIoHandler;
import io.netty.channel.local.LocalServerChannel;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ConnexChannelOnALiveConnectionTest {

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final int HELLO_ID = 0x00;

    private static final int GREETING_ID = 0x00;

    private static final int MAX_FRAME_LENGTH = 1024;

    // Small enough that an ordinary greeting overflows it, so a send can be refused by the frame
    // limit rather than by anything the registry knows about.
    private static final int TINY_FRAME_LENGTH = 4;

    private static final int LARGEST_NAME = 64;

    private static final int WAIT_SECONDS = 120;

    private static final Codec<Hello> HELLO_CODEC = new HelloCodec();

    private static final Codec<Greeting> GREETING_CODEC = new GreetingCodec();

    private EventLoopGroup sockets;

    private EventLoopGroup locals;

    @BeforeEach
    void startEventLoops() {
        this.sockets = new MultiThreadIoEventLoopGroup(2, NioIoHandler.newFactory());
        this.locals = new MultiThreadIoEventLoopGroup(1, LocalIoHandler.newFactory());
    }

    @AfterEach
    void stopEventLoops() throws InterruptedException {
        this.sockets.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS).await(WAIT_SECONDS, TimeUnit.SECONDS);
        this.locals.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS).await(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    @Test
    void aPlainNettyServerThatInstallsIntoTheChannelItAcceptedCompletesTheHelloExchange() throws Exception {
        final ConnexChannel connex =
                ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
        final Channel server = new ServerBootstrap()
                .group(this.sockets)
                .channel(NioServerSocketChannel.class)
                .childHandler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(final SocketChannel accepted) {
                        connex.install(accepted, (phase, connection) -> new Answering().on(connection));
                    }
                })
                .bind(new InetSocketAddress(0))
                .sync()
                .channel();

        // The client is deliberately not this framework's: it writes the frame by hand and reads the
        // answer as bytes, so what is asserted is what actually crossed the socket.
        final ByteCollector collected = new ByteCollector();
        final Channel client = new Bootstrap()
                .group(this.sockets)
                .channel(NioSocketChannel.class)
                .handler(collected)
                .connect(server.localAddress())
                .sync()
                .channel();
        try {
            client.writeAndFlush(framed(HELLO_ID, "ada")).sync();

            assertThat(collected.awaitHexOf(framedHexOf(GREETING_ID, "ada").length() / 2))
                    .as("the server decoded the framed hello, its listener answered on the "
                            + "connection the install handed it, and the answer came back framed")
                    .isEqualTo(framedHexOf(GREETING_ID, "ada"));
        } finally {
            client.close().sync();
            server.close().sync();
        }
    }

    @Test
    void sendsMadeFromAnotherThreadLeaveInTheOrderTheCallsReturnedIn() throws Exception {
        final Peer peer = connectedPeer();
        try {
            final List<String> sent = new ArrayList<>();
            for (int index = 0; index < 32; index++) {
                final String name = "name-" + index;
                sent.add(name);
                peer.acceptorSide().send(new Greeting(name));
            }

            assertThat(peer.initiatorHeard(sent.size()))
                    .as("a send made from outside the connection's event loop is ordered with "
                            + "respect to every other send, in the order the calls returned")
                    .isEqualTo(sent);
        } finally {
            peer.close();
        }
    }

    @Test
    void aPacketThePhaseDoesNotRegisterClosesTheConnectionWhenTheSendCameFromAnotherThread()
            throws Exception {
        final Peer peer = connectedPeer();
        try {
            final CountDownLatch ended = new CountDownLatch(1);
            peer.acceptorSide().onClose(closed -> ended.countDown());

            peer.acceptorSide().send(new Hello("ada"));

            assertThat(ended.await(WAIT_SECONDS, TimeUnit.SECONDS))
                    .as("the caller has already returned, so the mistake closes the connection "
                            + "instead of being thrown at nobody")
                    .isTrue();
        } finally {
            peer.close();
        }
    }

    @Test
    void aPacketTooLongForTheFrameLimitClosesTheConnectionWhenTheSendCameFromAnotherThread() throws Exception {
        final Peer peer = connectedPeer(TINY_FRAME_LENGTH);
        try {
            final CountDownLatch ended = new CountDownLatch(1);
            peer.acceptorSide().onClose(closed -> ended.countDown());

            peer.acceptorSide().send(new Greeting("a name too long for four bytes"));

            assertThat(ended.await(WAIT_SECONDS, TimeUnit.SECONDS))
                    .as("the caller has already returned, so the frame encoder's refusal closes the "
                            + "connection instead of being thrown at nobody")
                    .isTrue();
        } finally {
            peer.close();
        }
    }

    @Test
    void installingIntoAChannelThatHasNeverBeenRegisteredIsRefused() throws Exception {
        final ConnexChannel connex =
                ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
        final NioSocketChannel channel = new NioSocketChannel();
        try {
            assertThatThrownBy(() -> connex.install(channel,
                    (phase, connection) -> new Answering().on(connection)))
                    .as("a channel that was never registered has no event loop to install onto")
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("registered with none");
        } finally {
            // Never registered, so there is no event loop to close it on; registering it briefly is
            // what lets it close cleanly instead of leaking the socket this constructor already opened.
            this.sockets.register(channel).sync();
            channel.close().sync();
        }
    }

    @Test
    void installingIntoARegisteredChannelWithNoPeerAddressYetIsRefused() throws Exception {
        final ConnexChannel connex =
                ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
        final NioSocketChannel channel = new NioSocketChannel();
        this.sockets.register(channel).sync();
        try {
            final AtomicReference<Throwable> caught = new AtomicReference<>();
            final CountDownLatch done = new CountDownLatch(1);
            channel.eventLoop().execute(() -> {
                try {
                    connex.install(channel, (phase, connection) -> new Answering().on(connection));
                } catch (final Throwable failure) {
                    caught.set(failure);
                } finally {
                    done.countDown();
                }
            });

            assertThat(done.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
            assertThat(caught.get())
                    .as("a channel that is registered but never connected has no peer address yet")
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("has none yet");
        } finally {
            channel.close().sync();
        }
    }

    @Test
    void aPacketHandedToSendBeforeCloseIsWrittenRatherThanFailedByTheCloseThatFollowsIt() throws Exception {
        final Peer peer = connectedPeer();
        try {
            peer.acceptorSide().send(new Greeting("goodbye"));
            peer.acceptorSide().close();

            assertThat(peer.initiatorHeard(1))
                    .as("Netty's own close fails whatever has not left rather than waiting for it, "
                            + "so a close that did not wait would drop this packet")
                    .containsExactly("goodbye");
        } finally {
            peer.close();
        }
    }

    @Test
    void everyCloseListenerRunsExactlyOnceHoweverManyThreadsCloseTheConnection() throws Exception {
        final Peer peer = connectedPeer();
        try {
            final AtomicInteger runs = new AtomicInteger();
            peer.acceptorSide().onClose(closed -> runs.incrementAndGet());
            final CountDownLatch ended = new CountDownLatch(1);
            peer.acceptorSide().onClose(closed -> ended.countDown());

            final List<Thread> closers = new ArrayList<>();
            for (int index = 0; index < 4; index++) {
                closers.add(Thread.ofPlatform().start(peer.acceptorSide()::close));
            }
            for (final Thread closer : closers) {
                closer.join();
            }

            assertThat(ended.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
            assertThat(runs.get())
                    .as("four threads racing to close one connection is a supported situation, and "
                            + "a listener still runs once")
                    .isEqualTo(1);
        } finally {
            peer.close();
        }
    }

    @Test
    void aCloseListenerRegisteredAfterTheConnectionEndedRunsBeforeTheRegistrationReturns() throws Exception {
        final Peer peer = connectedPeer();
        try {
            final CountDownLatch ended = new CountDownLatch(1);
            peer.acceptorSide().onClose(closed -> ended.countDown());
            peer.acceptorSide().close();
            assertThat(ended.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();

            final AtomicReference<Thread> ranOn = new AtomicReference<>();
            peer.acceptorSide().onClose(closed -> ranOn.set(Thread.currentThread()));

            assertThat(ranOn.get())
                    .as("a connection that closed between being handed over and being registered "
                            + "against is a race no caller can win, so a late listener runs rather "
                            + "than being dropped - here, on the registering thread")
                    .isSameAs(Thread.currentThread());
        } finally {
            peer.close();
        }
    }

    @Test
    void aCloseListenerIsHandedAConnectionThatStillAnswersWithThePhaseItEndedIn() throws Exception {
        final Peer peer = connectedPeer();
        try {
            final AtomicReference<PhaseId> reported = new AtomicReference<>();
            final CountDownLatch ended = new CountDownLatch(1);
            peer.acceptorSide().onClose(closed -> {
                reported.set(closed.phase());
                ended.countDown();
            });

            peer.acceptorSide().close();

            assertThat(ended.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
            assertThat(reported.get()).isEqualTo(LOGIN);
        } finally {
            peer.close();
        }
    }

    @Test
    void thePhaseIsReadableFromAThreadThatIsNotTheConnectionsEventLoop() throws Exception {
        final Peer peer = connectedPeer();
        try {
            assertThat(peer.acceptorSide().phase())
                    .as("the copy of the phase this handle answers with is published safely, "
                            + "because neither engine holder's own copy may be")
                    .isEqualTo(LOGIN);
        } finally {
            peer.close();
        }
    }

    @Test
    void installingFromAThreadThatIsNotTheChannelsEventLoopIsRefused() throws Exception {
        final Peer peer = connectedPeer();
        try {
            final ConnexChannel connex =
                    ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);

            assertThatThrownBy(() -> connex.install(peer.accepted(),
                    (phase, connection) -> new Answering().on(connection)))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("on its own event loop");
        } finally {
            peer.close();
        }
    }

    @Test
    void uninstallingFromAThreadThatIsNotTheChannelsEventLoopIsRefused() throws Exception {
        final Peer peer = connectedPeer();
        try {
            final ConnexChannel connex =
                    ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);

            assertThatThrownBy(() -> connex.uninstall(peer.accepted()))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("on its own event loop");
        } finally {
            peer.close();
        }
    }

    // A connected pair over Netty's in-memory transport: both ends run on a real event loop the test
    // thread is not, which is what every off-loop claim above needs and what an EmbeddedChannel,
    // whose loop calls every thread its own, cannot provide.
    private Peer connectedPeer() throws InterruptedException {
        return connectedPeer(MAX_FRAME_LENGTH);
    }

    private Peer connectedPeer(final int maxFrameLength) throws InterruptedException {
        final LocalAddress address = new LocalAddress("connex-install-" + System.nanoTime());
        final ConnexChannel acceptor =
                ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, maxFrameLength);
        final ConnexChannel initiator =
                ConnexChannel.forProtocol(protocol(), PacketDirection.TO_INITIATOR, maxFrameLength);
        final AtomicReference<Connection> acceptorSide = new AtomicReference<>();
        final AtomicReference<Channel> accepted = new AtomicReference<>();
        final CountDownLatch installed = new CountDownLatch(1);

        final Channel server = new ServerBootstrap()
                .group(this.locals)
                .channel(LocalServerChannel.class)
                .childHandler(new ChannelInitializer<LocalChannel>() {
                    @Override
                    protected void initChannel(final LocalChannel child) {
                        acceptorSide.set(acceptor.install(child,
                                (phase, connection) -> new Answering().on(connection)));
                        accepted.set(child);
                        installed.countDown();
                    }
                })
                .bind(address)
                .sync()
                .channel();

        final Recording recording = new Recording();
        // No initializer worth the name on this end: a channel has no peer address to answer with
        // until it is connected, so the initiator installs from the event loop after the connect
        // rather than from an initializer that runs before it.
        final Channel client = new Bootstrap()
                .group(this.locals)
                .channel(LocalChannel.class)
                .handler(new ChannelInboundHandlerAdapter())
                .connect(address)
                .sync()
                .channel();
        final CountDownLatch clientInstalled = new CountDownLatch(1);
        client.eventLoop().execute(() -> {
            initiator.install(client, (phase, connection) -> recording);
            clientInstalled.countDown();
        });
        assertThat(clientInstalled.await(WAIT_SECONDS, TimeUnit.SECONDS))
                .as("the initiating channel has to have been installed into before the test runs")
                .isTrue();
        assertThat(installed.await(WAIT_SECONDS, TimeUnit.SECONDS))
                .as("the accepted channel has to have been installed into before the test runs")
                .isTrue();
        return new Peer(server, client, accepted.get(), acceptorSide.get(), recording);
    }

    private record Peer(Channel server,
                        Channel client,
                        Channel accepted,
                        Connection acceptorSide,
                        Recording recording) {

        private List<String> initiatorHeard(final int count) throws InterruptedException {
            return this.recording.awaitAtLeast(count);
        }

        private void close() throws InterruptedException {
            this.client.close().sync();
            this.server.close().sync();
        }
    }

    private static Protocol protocol() {
        return new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, HELLO_ID,
                        Hello.class, HelloListener.class, HELLO_CODEC)
                .register(LOGIN, PacketDirection.TO_INITIATOR, GREETING_ID,
                        Greeting.class, GreetingListener.class, GREETING_CODEC)
                .build();
    }

    // Direct rather than heap: this frame is handed to a pipeline that owns it afterwards, and
    // Netty's leak detector never sees an unpooled heap buffer at any detection level.
    private static ByteBuf framed(final int packetId, final @NotNull String name) {
        final ByteBuf payload = Unpooled.directBuffer();
        final PacketBuffer body = PacketBuffer.wrapping(payload);
        body.writeVarInt(packetId);
        body.writeString(name);
        final ByteBuf frame = Unpooled.directBuffer();
        PacketBuffer.wrapping(frame).writeVarInt(payload.readableBytes());
        frame.writeBytes(payload);
        payload.release();
        return frame;
    }

    private static String framedHexOf(final int packetId, final @NotNull String name) {
        final ByteBuf frame = framed(packetId, name);
        final String hex = ByteBufUtil.hexDump(frame);
        frame.release();
        return hex;
    }

    interface HelloListener extends PacketListener {

        void onHello(Hello packet);
    }

    interface GreetingListener extends PacketListener {

        void onGreeting(Greeting packet);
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

    record Greeting(String name) implements Packet<GreetingListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            buffer.writeString(this.name);
        }

        @Override
        public void handle(final @NotNull GreetingListener listener) {
            listener.onGreeting(this);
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

    record GreetingCodec() implements Codec<Greeting> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Greeting value) {
            value.write(buffer);
        }

        @Override
        public @NotNull Greeting decode(final @NotNull PacketBuffer buffer) {
            return new Greeting(buffer.readString(LARGEST_NAME));
        }
    }

    private static final class Answering implements HelloListener, GreetingListener {

        private Connection connection;

        private Answering on(final @NotNull Connection established) {
            this.connection = established;
            return this;
        }

        @Override
        public void onHello(final Hello packet) {
            this.connection.send(new Greeting(packet.name()));
        }

        @Override
        public void onGreeting(final Greeting packet) {
            // The acceptor never reads one; the initiator's own listener is Recording.
        }
    }

    private static final class Recording implements HelloListener, GreetingListener {

        private final LinkedBlockingQueue<String> heard = new LinkedBlockingQueue<>();

        private List<String> awaitAtLeast(final int count) throws InterruptedException {
            final List<String> collected = new ArrayList<>();
            for (int index = 0; index < count; index++) {
                final String next = this.heard.poll(WAIT_SECONDS, TimeUnit.SECONDS);
                if (next == null) {
                    break;
                }
                collected.add(next);
            }
            return collected;
        }

        @Override
        public void onHello(final Hello packet) {
            this.heard.add(packet.name());
        }

        @Override
        public void onGreeting(final Greeting packet) {
            this.heard.add(packet.name());
        }
    }

    // Collects everything that arrives on a socket, so a test can assert on the bytes rather than on
    // anything this framework decoded from them.
    private static final class ByteCollector extends ChannelInboundHandlerAdapter {

        private final LinkedBlockingQueue<Byte> arrived = new LinkedBlockingQueue<>();

        private String awaitHexOf(final int count) throws InterruptedException {
            final StringBuilder hex = new StringBuilder();
            for (int index = 0; index < count; index++) {
                final Byte next = this.arrived.poll(WAIT_SECONDS, TimeUnit.SECONDS);
                if (next == null) {
                    break;
                }
                hex.append(String.format("%02x", next));
            }
            return hex.toString();
        }

        @Override
        public void channelRead(final ChannelHandlerContext ctx, final Object message) {
            if (message instanceof final ByteBuf bytes) {
                try {
                    while (bytes.isReadable()) {
                        this.arrived.add(bytes.readByte());
                    }
                } finally {
                    bytes.release();
                }
                return;
            }
            ctx.fireChannelRead(message);
        }
    }
}
