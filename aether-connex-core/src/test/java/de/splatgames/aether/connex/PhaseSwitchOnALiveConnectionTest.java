package de.splatgames.aether.connex;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.PhaseBoundaryRefusedException;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseAttributes;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.protocol.SecurityLevel;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import io.netty.bootstrap.Bootstrap;
import io.netty.bootstrap.ServerBootstrap;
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
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

class PhaseSwitchOnALiveConnectionTest {

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final PhaseId PLAY = PhaseId.of("play");

    private static final PhaseId NOWHERE = PhaseId.of("nowhere");

    private static final int HELLO_ID = 0x00;

    private static final int MOVE_ID = 0x00;

    private static final int GREETING_ID = 0x00;

    private static final int TICK_ID = 0x01;

    private static final int MAX_FRAME_LENGTH = 1024;

    private static final int LARGEST_NAME = 64;

    private static final int WAIT_SECONDS = 120;

    private static final Codec<Hello> HELLO_CODEC = new HelloCodec();

    private static final Codec<Move> MOVE_CODEC = new MoveCodec();

    private static final Codec<Greeting> GREETING_CODEC = new GreetingCodec();

    private static final Codec<Tick> TICK_CODEC = new TickCodec();

    private EventLoopGroup locals;

    @BeforeEach
    void startEventLoops() {
        this.locals = new MultiThreadIoEventLoopGroup(1, LocalIoHandler.newFactory());
    }

    @AfterEach
    void stopEventLoops() throws InterruptedException {
        this.locals.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS).await(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    @Test
    void aSwitchAskedForFromAnotherThreadTakesEffectOnTheConnectionsOwnEventLoop() throws Exception {
        final Peer peer = connectedPeer();
        try {
            peer.acceptorSide().enterPhase(PLAY);
            peer.settle();

            assertThat(peer.acceptorSide().phase())
                    .as("the change is handed to the loop the two engine copies belong to rather "
                            + "than written from the thread that asked for it")
                    .isEqualTo(PLAY);
        } finally {
            peer.close();
        }
    }

    @Test
    void aTransitionTheProtocolDoesNotDeclareClosesTheConnectionWhenItWasAskedForFromAnotherThread()
            throws Exception {
        final Peer peer = connectedPeer();
        try {
            final CountDownLatch ended = new CountDownLatch(1);
            peer.acceptorSide().onClose(closed -> ended.countDown());

            assertThatCode(() -> peer.acceptorSide().enterPhase(NOWHERE))
                    .as("the caller has already returned by the time the loop runs this, so there "
                            + "is nowhere left to throw the mistake")
                    .doesNotThrowAnyException();

            assertThat(ended.await(WAIT_SECONDS, TimeUnit.SECONDS))
                    .as("so it is reported through the pipeline and closes the connection instead "
                            + "of being swallowed")
                    .isTrue();
        } finally {
            peer.close();
        }
    }

    @Test
    void aPhaseRequiringEncryptionClosesTheConnectionWhenEnteredFromAnotherThreadWithoutAProtectedChannel()
            throws Exception {
        final Peer peer = connectedPeer(protocolWithEncryptedPlay());
        try {
            final CountDownLatch ended = new CountDownLatch(1);
            peer.acceptorSide().onClose(closed -> ended.countDown());

            assertThatCode(() -> peer.acceptorSide().enterPhase(PLAY))
                    .as("the caller has already returned by the time the loop runs this, so there "
                            + "is nowhere left to throw AC3004 either - this is the off-loop branch "
                            + "the on-loop tests in EncryptionGateTest cannot reach")
                    .doesNotThrowAnyException();

            assertThat(ended.await(WAIT_SECONDS, TimeUnit.SECONDS))
                    .as("so the refusal that would throw on the event loop closes the connection "
                            + "instead, exactly as an undeclared transition does")
                    .isTrue();
            final Throwable reported = peer.reported().get(WAIT_SECONDS, TimeUnit.SECONDS);
            assertThat(reported)
                    .as("the close is reported to the pipeline as the refusal of the gate")
                    .isInstanceOfSatisfying(PhaseBoundaryRefusedException.class, refusal ->
                            assertThat(refusal.code()).isEqualTo(Diagnostics.PHASE_REQUIRES_A_PROTECTED_CHANNEL));
            assertThat(peer.acceptorSide().phase())
                    .as("a refused move leaves the connection in the phase it was in")
                    .isEqualTo(LOGIN);
        } finally {
            peer.close();
        }
    }

    @Test
    void aPacketSentFromAnotherThreadBeforeASwitchIsWrittenInThePhaseBeingLeftAndOneAfterItInTheOneEntered()
            throws Exception {
        final Peer peer = connectedPeer();
        try {
            peer.acceptorSide().send(new Greeting("ada"));
            peer.acceptorSide().enterPhase(PLAY);
            peer.acceptorSide().send(new Tick("ada"));

            assertThat(peer.initiatorHeard(2))
                    .as("a switch made from another thread is ordered against the sends made from "
                            + "that thread the way two sends are ordered against each other, and the "
                            + "peer - which moved on as it handled the greeting, on its own loop - "
                            + "read the second frame against the phase the first one ended")
                    .containsExactly("greeting ada", "tick ada");
            assertThat(peer.initiatorSide().phase())
                    .as("both ends cut the stream at the same packet though at different moments")
                    .isEqualTo(PLAY);
        } finally {
            peer.close();
        }
    }

    private Peer connectedPeer() throws Exception {
        return connectedPeer(protocol());
    }

    private Peer connectedPeer(final @NotNull Protocol protocol) throws Exception {
        final LocalAddress address = new LocalAddress("connex-phase-switch-" + System.nanoTime());
        final ConnexChannel acceptorInstaller =
                ConnexChannel.forProtocol(protocol, PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
        final ConnexChannel initiatorInstaller =
                ConnexChannel.forProtocol(protocol, PacketDirection.TO_INITIATOR, MAX_FRAME_LENGTH);
        final AtomicReference<Connection> acceptorSide = new AtomicReference<>();
        final AtomicReference<Channel> accepted = new AtomicReference<>();
        final CompletableFuture<Throwable> reported = new CompletableFuture<>();
        final CountDownLatch installed = new CountDownLatch(1);

        final Channel server = new ServerBootstrap()
                .group(this.locals)
                .channel(LocalServerChannel.class)
                .childHandler(new ChannelInitializer<LocalChannel>() {
                    @Override
                    protected void initChannel(final LocalChannel child) {
                        acceptorSide.set(acceptorInstaller.install(child,
                                (phase, connection) -> new AcceptorRecorder()));
                        child.pipeline().addLast(new FirstFailure(reported));
                        accepted.set(child);
                        installed.countDown();
                    }
                })
                .bind(address)
                .sync()
                .channel();

        // No initializer on this end: a channel has no peer address to answer with until it is
        // connected, so the initiator installs from its event loop after the connect rather than
        // from an initializer that runs before it.
        final Channel client = new Bootstrap()
                .group(this.locals)
                .channel(LocalChannel.class)
                .handler(new ChannelInboundHandlerAdapter())
                .connect(address)
                .sync()
                .channel();
        final InitiatorRecorder heard = new InitiatorRecorder();
        final Connection initiatorSide = client.eventLoop()
                .submit(() -> initiatorInstaller.install(client, (phase, connection) -> heard.on(connection)))
                .get(WAIT_SECONDS, TimeUnit.SECONDS);
        assertThat(installed.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
        return new Peer(server, client, accepted.get(), acceptorSide.get(), initiatorSide, heard, reported);
    }

    private static Protocol protocol() {
        return new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY)
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, HELLO_ID,
                        Hello.class, HelloListener.class, HELLO_CODEC)
                .register(PLAY, PacketDirection.TO_ACCEPTOR, MOVE_ID,
                        Move.class, MoveListener.class, MOVE_CODEC)
                .register(LOGIN, PacketDirection.TO_INITIATOR, GREETING_ID,
                        Greeting.class, GreetingListener.class, GREETING_CODEC)
                .register(PLAY, PacketDirection.TO_INITIATOR, TICK_ID,
                        Tick.class, TickListener.class, TICK_CODEC)
                .build();
    }

    // The same shape as protocol(), except PLAY requires an encrypted channel and neither peer ever
    // installs one - so the runtime gate, rather than an undeclared transition, is what has to
    // refuse the move and close the connection.
    private static Protocol protocolWithEncryptedPlay() {
        return new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY, PhaseAttributes.defaults().withSecurityLevel(SecurityLevel.ENCRYPTED))
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, HELLO_ID,
                        Hello.class, HelloListener.class, HELLO_CODEC)
                .register(PLAY, PacketDirection.TO_ACCEPTOR, MOVE_ID,
                        Move.class, MoveListener.class, MOVE_CODEC)
                .register(LOGIN, PacketDirection.TO_INITIATOR, GREETING_ID,
                        Greeting.class, GreetingListener.class, GREETING_CODEC)
                .register(PLAY, PacketDirection.TO_INITIATOR, TICK_ID,
                        Tick.class, TickListener.class, TICK_CODEC)
                .build();
    }

    private record Peer(@NotNull Channel server,
                        @NotNull Channel client,
                        @NotNull Channel accepted,
                        @NotNull Connection acceptorSide,
                        @NotNull Connection initiatorSide,
                        @NotNull InitiatorRecorder heard,
                        @NotNull CompletableFuture<Throwable> reported) {

        // Runs an empty task on each end's loop and waits for it, which is done only once every task
        // queued ahead of it - the switch this test asked for among them - has run.
        private void settle() throws Exception {
            this.accepted.eventLoop().submit(() -> {
            }).get(WAIT_SECONDS, TimeUnit.SECONDS);
            this.client.eventLoop().submit(() -> {
            }).get(WAIT_SECONDS, TimeUnit.SECONDS);
        }

        private List<String> initiatorHeard(final int count) throws InterruptedException {
            return this.heard.take(count);
        }

        private void close() throws InterruptedException {
            this.client.close().sync();
            this.accepted.close().sync();
            this.server.close().sync();
        }
    }

    // The last handler of the acceptor: keeps the first failure reported to the pipeline, and closes
    // the connection on it as the tail would.
    private static final class FirstFailure extends ChannelInboundHandlerAdapter {

        private final CompletableFuture<Throwable> reported;

        private FirstFailure(final @NotNull CompletableFuture<Throwable> reported) {
            this.reported = reported;
        }

        @Override
        public void exceptionCaught(final ChannelHandlerContext ctx, final Throwable cause) {
            this.reported.complete(cause);
            ctx.close();
        }
    }

    interface HelloListener extends PacketListener {

        void onHello(Hello packet);
    }

    interface MoveListener extends PacketListener {

        void onMove(Move packet);
    }

    interface GreetingListener extends PacketListener {

        void onGreeting(Greeting packet);
    }

    interface TickListener extends PacketListener {

        void onTick(Tick packet);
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

    record Move(String name) implements Packet<MoveListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            buffer.writeString(this.name);
        }

        @Override
        public void handle(final @NotNull MoveListener listener) {
            listener.onMove(this);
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

    record Tick(String name) implements Packet<TickListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            buffer.writeString(this.name);
        }

        @Override
        public void handle(final @NotNull TickListener listener) {
            listener.onTick(this);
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

    record MoveCodec() implements Codec<Move> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Move value) {
            value.write(buffer);
        }

        @Override
        public @NotNull Move decode(final @NotNull PacketBuffer buffer) {
            return new Move(buffer.readString(LARGEST_NAME));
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

    record TickCodec() implements Codec<Tick> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Tick value) {
            value.write(buffer);
        }

        @Override
        public @NotNull Tick decode(final @NotNull PacketBuffer buffer) {
            return new Tick(buffer.readString(LARGEST_NAME));
        }
    }

    private static final class AcceptorRecorder implements HelloListener, MoveListener {

        @Override
        public void onHello(final Hello packet) {
            // Nothing to record: this end is the one the tests drive from another thread.
        }

        @Override
        public void onMove(final Move packet) {
            // Same.
        }
    }

    // The end the tests read from, so what it heard crosses back to the test thread through a queue
    // rather than through a list two threads would be racing over.
    private static final class InitiatorRecorder implements GreetingListener, TickListener {

        private final LinkedBlockingQueue<String> heard = new LinkedBlockingQueue<>();

        private Connection connection;

        private InitiatorRecorder on(final @NotNull Connection established) {
            this.connection = established;
            return this;
        }

        private List<String> take(final int count) throws InterruptedException {
            final List<String> taken = new ArrayList<>();
            for (int index = 0; index < count; index++) {
                final String next = this.heard.poll(WAIT_SECONDS, TimeUnit.SECONDS);
                if (next == null) {
                    break;
                }
                taken.add(next);
            }
            return taken;
        }

        @Override
        public void onGreeting(final Greeting packet) {
            this.heard.add("greeting " + packet.name());
            // The packet that ends the phase on this end, so the move follows handling it and the
            // frame behind it is read against the phase being entered.
            this.connection.enterPhase(PLAY);
        }

        @Override
        public void onTick(final Tick packet) {
            this.heard.add("tick " + packet.name());
        }
    }
}
