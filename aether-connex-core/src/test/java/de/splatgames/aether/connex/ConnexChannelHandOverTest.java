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
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.nio.NioSocketChannel;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What happens to a send, a phase change and a close that a thread other than the connection's
 * event loop hands over: a failure of any kind closes the connection, and a call made on the loop
 * afterwards does not overtake it.
 *
 * <p>The ordering tests are deterministic rather than racy: the client's listener blocks its own
 * event loop on a latch while the test thread makes its call, so the handed-over call is certainly
 * waiting when the listener acts.
 */
class ConnexChannelHandOverTest {

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final PhaseId REPORTING = PhaseId.of("reporting");

    private static final int MAX_FRAME_LENGTH = 1024;

    private static final int WAIT_SECONDS = 30;

    /**
     * The reading that makes the server answer with {@link Go}.
     */
    private static final int START = 0;

    /**
     * The reading after which the server moves into {@link #REPORTING}.
     */
    private static final int LAST_OF_LOGIN = 100;

    private Connex.Server server;

    private final BlockingQueue<Packet<?>> receivedByTheServer = new LinkedBlockingQueue<>();

    private final CountDownLatch serverSideClosed = new CountDownLatch(1);

    private EventLoopGroup clientLoops;

    @BeforeEach
    void startTheServer() throws Exception {
        this.server = Connex.server(protocol(), new InetSocketAddress(InetAddress.getLoopbackAddress(), 0),
                MAX_FRAME_LENGTH, (phase, connection) -> {
                    connection.onClose(closed -> this.serverSideClosed.countDown());
                    return (Listener) packet -> {
                        this.receivedByTheServer.add(packet);
                        if (packet instanceof Reading(final int n) && n == START) {
                            connection.send(new Go());
                        } else if (packet instanceof Reading(final int n) && n == LAST_OF_LOGIN) {
                            connection.enterPhase(REPORTING);
                        }
                    };
                });
        this.clientLoops = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
    }

    @AfterEach
    void stopEverything() throws InterruptedException {
        this.server.close();
        this.clientLoops.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS).await(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    static Stream<Arguments> packetsWhoseWriteFails() {
        return Stream.of(
                Arguments.of(new Nameless(null), NullPointerException.class),
                Arguments.of(new Refusing(), IllegalStateException.class));
    }

    @ParameterizedTest
    @MethodSource("packetsWhoseWriteFails")
    void aPacketWhoseWriteFailsOnAnotherThreadIsReportedAndClosesTheConnection(
            final Packet<?> faulty, final Class<? extends Throwable> failure) throws Exception {
        final Client client = connect(connection -> { });
        client.connection.send(new Reading(1));
        client.connection.send(faulty);
        client.connection.send(new Reading(2));

        assertThat(client.closed.await(WAIT_SECONDS, TimeUnit.SECONDS))
                .as("a packet that cannot be written from another thread is a mistake that has to "
                        + "close the connection, whatever the exception is, not only an "
                        + "IllegalArgumentException")
                .isTrue();
        assertThat(client.reported.get())
                .as("the failure is reported through the pipeline before the close")
                .isInstanceOf(failure);
        assertThat(this.serverSideClosed.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
        assertThat(List.copyOf(this.receivedByTheServer))
                .as("the reading before the faulty packet left, the one after it was discarded by the "
                        + "close rather than sent as if nothing had happened")
                .containsExactly(new Reading(1));
    }

    @Test
    void aSendOnTheEventLoopDoesNotOvertakeASendOfAnotherThreadThatReturnedBeforeIt() throws Exception {
        final Client client = connectAndBlockTheClientLoop(connection -> connection.send(new Reading(2)));
        client.connection.send(new Reading(1));
        client.handedOver.countDown();

        assertThat(next()).isEqualTo(new Reading(START));
        assertThat(next())
                .as("the test thread's send returned before the listener's was made, so it is written first")
                .isEqualTo(new Reading(1));
        assertThat(next()).isEqualTo(new Reading(2));
    }

    @Test
    void aPhaseChangeOnTheEventLoopDoesNotOvertakeASendOfAnotherThreadThatReturnedBeforeIt() throws Exception {
        final Client client = connectAndBlockTheClientLoop(connection -> {
            connection.enterPhase(REPORTING);
            connection.send(new Report(7));
        });
        client.connection.send(new Reading(LAST_OF_LOGIN));
        client.handedOver.countDown();

        assertThat(next()).isEqualTo(new Reading(START));
        assertThat(next())
                .as("the packet of the phase being left was handed over before the change was made, so "
                        + "it is encoded in that phase rather than refused by the next one")
                .isEqualTo(new Reading(LAST_OF_LOGIN));
        assertThat(next()).isEqualTo(new Report(7));
        assertThat(client.closed.getCount()).as("nothing was refused, so nothing closed").isEqualTo(1);
    }

    @Test
    void aCloseOnTheEventLoopDoesNotDiscardASendOfAnotherThreadThatReturnedBeforeIt() throws Exception {
        final Client client = connectAndBlockTheClientLoop(Connection::close);
        client.connection.send(new Reading(1));
        client.handedOver.countDown();

        assertThat(this.serverSideClosed.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
        assertThat(List.copyOf(this.receivedByTheServer))
                .as("the send returned before the listener closed, so it is written before the close")
                .containsExactly(new Reading(START), new Reading(1));
    }

    @Test
    void aSendAndAPhaseChangeHandedOverAsOneStepAreWrittenInThePhaseBeingLeft() throws Exception {
        final Client client = connect(connection -> { });
        client.connection.sendAndRequestPhase(new Reading(LAST_OF_LOGIN), REPORTING);
        client.connection.send(new Report(3));

        assertThat(next()).isEqualTo(new Reading(LAST_OF_LOGIN));
        assertThat(next()).isEqualTo(new Report(3));
        assertThat(client.connection.phase()).isEqualTo(REPORTING);
    }

    @Test
    void aPacketThatCannotBeWrittenLeavesThePhaseWhereItWasWhenHandedOverAsOneStep() throws Exception {
        final Client client = connect(connection -> { });
        client.connection.sendAndRequestPhase(new Nameless(null), REPORTING);

        assertThat(client.closed.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
        assertThat(client.reported.get()).isInstanceOf(NullPointerException.class);
        assertThat(client.connection.phase())
                .as("the move belongs after the packet, and there was no packet")
                .isEqualTo(LOGIN);
    }

    private @NotNull Packet<?> next() throws InterruptedException {
        final Packet<?> packet = this.receivedByTheServer.poll(WAIT_SECONDS, TimeUnit.SECONDS);
        assertThat(packet).as("the server received another packet in time").isNotNull();
        return packet;
    }

    /**
     * Connects a client whose listener, on receiving {@link Go}, blocks its own event loop until the
     * test thread has handed something over and then runs the given action on that loop.
     */
    private @NotNull Client connectAndBlockTheClientLoop(final @NotNull Consumer<Connection> onTheLoop)
            throws Exception {
        final CountDownLatch listenerRunning = new CountDownLatch(1);
        final CountDownLatch handedOver = new CountDownLatch(1);
        final Client client = connect(connection -> {
            listenerRunning.countDown();
            try {
                assertThat(handedOver.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
            } catch (final InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            }
            onTheLoop.accept(connection);
        }, handedOver);
        client.connection.send(new Reading(START));
        assertThat(listenerRunning.await(WAIT_SECONDS, TimeUnit.SECONDS))
                .as("the client's listener is running on its event loop")
                .isTrue();
        return client;
    }

    private @NotNull Client connect(final @NotNull Consumer<Connection> onGo) throws Exception {
        return connect(onGo, new CountDownLatch(0));
    }

    private @NotNull Client connect(final @NotNull Consumer<Connection> onGo, final @NotNull CountDownLatch handedOver)
            throws Exception {
        final ConnexChannel connex =
                ConnexChannel.forProtocol(protocol(), PacketDirection.TO_INITIATOR, MAX_FRAME_LENGTH);
        final AtomicReference<Throwable> reported = new AtomicReference<>();
        final CountDownLatch closed = new CountDownLatch(1);
        final Channel channel = new Bootstrap()
                .group(this.clientLoops)
                .channel(NioSocketChannel.class)
                .option(ChannelOption.AUTO_READ, false)
                .handler(new ChannelInitializer<>() {
                    @Override
                    protected void initChannel(final @NotNull Channel ch) {
                    }
                })
                .connect(this.server.localAddress())
                .sync()
                .channel();
        final Connection connection = channel.eventLoop().submit(() -> {
            final Connection installed = connex.install(channel, (phase, c) -> (Listener) packet -> {
                if (packet instanceof Go) {
                    onGo.accept(c);
                }
            });
            channel.pipeline().addLast(new ChannelInboundHandlerAdapter() {
                @Override
                public void exceptionCaught(final ChannelHandlerContext ctx, final Throwable cause) {
                    reported.compareAndSet(null, cause);
                }
            });
            installed.onClose(c -> closed.countDown());
            channel.config().setAutoRead(true);
            return installed;
        }).get(WAIT_SECONDS, TimeUnit.SECONDS);
        return new Client(connection, closed, reported, handedOver);
    }

    private record Client(Connection connection, CountDownLatch closed, AtomicReference<Throwable> reported,
                          CountDownLatch handedOver) {
    }

    private static Protocol protocol() {
        return new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(REPORTING)
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, REPORTING)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0, Reading.class, Listener.class, Reading.CODEC)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 1, Nameless.class, Listener.class, Nameless.CODEC)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 2, Refusing.class, Listener.class, Refusing.CODEC)
                .register(LOGIN, PacketDirection.TO_INITIATOR, 0, Go.class, Listener.class, Go.CODEC)
                .register(REPORTING, PacketDirection.TO_ACCEPTOR, 0, Report.class, Listener.class, Report.CODEC)
                .build();
    }

    interface Listener extends PacketListener {

        void on(Packet<?> packet);
    }

    record Reading(int n) implements Packet<Listener> {

        static final Codec<Reading> CODEC = Codec.decoding(Reading.class, in -> new Reading(in.readVarInt()));

        @Override
        public void write(final @NotNull PacketBuffer out) {
            out.writeVarInt(this.n);
        }

        @Override
        public void handle(final @NotNull Listener listener) {
            listener.on(this);
        }
    }

    record Report(int n) implements Packet<Listener> {

        static final Codec<Report> CODEC = Codec.decoding(Report.class, in -> new Report(in.readVarInt()));

        @Override
        public void write(final @NotNull PacketBuffer out) {
            out.writeVarInt(this.n);
        }

        @Override
        public void handle(final @NotNull Listener listener) {
            listener.on(this);
        }
    }

    /**
     * A packet whose write throws {@link NullPointerException} when its name is {@code null}.
     */
    record Nameless(String name) implements Packet<Listener> {

        static final Codec<Nameless> CODEC = Codec.decoding(Nameless.class, in -> new Nameless(in.readString(64)));

        @Override
        public void write(final @NotNull PacketBuffer out) {
            out.writeString(this.name);
        }

        @Override
        public void handle(final @NotNull Listener listener) {
            listener.on(this);
        }
    }

    /**
     * A packet whose write always throws {@link IllegalStateException}.
     */
    record Refusing() implements Packet<Listener> {

        static final Codec<Refusing> CODEC = Codec.decoding(Refusing.class, in -> new Refusing());

        @Override
        public void write(final @NotNull PacketBuffer out) {
            throw new IllegalStateException("this packet cannot be written");
        }

        @Override
        public void handle(final @NotNull Listener listener) {
            listener.on(this);
        }
    }

    record Go() implements Packet<Listener> {

        static final Codec<Go> CODEC = Codec.decoding(Go.class, in -> new Go());

        @Override
        public void write(final @NotNull PacketBuffer out) {
        }

        @Override
        public void handle(final @NotNull Listener listener) {
            listener.on(this);
        }
    }
}
