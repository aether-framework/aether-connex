package de.splatgames.aether.connex;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.DispatchMode;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseAttributes;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * An answer and the phase change that belongs to it, made from a thread that is not the event loop,
 * as one step: a peer that waits for the answer and then sends its next packet has that packet read
 * in the phase being entered, on every connection.
 *
 * <p>The peers are plain sockets that write the frames by hand, so nothing on their side can hide
 * the race. Before {@link Connection#sendAndRequestPhase(Packet, PhaseId)} was carried out as one
 * step, a few percent of the connections were refused with {@code AC4010}, because the loop read the
 * peer's next packet between writing the answer and moving.
 */
class AnswerAndPhaseChangeInOneStepTest {

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final PhaseId OPEN = PhaseId.of("open");

    private static final int CONNECTIONS = 2_000;

    private static final int PEER_THREADS = 16;

    private static final int WAIT_SECONDS = 120;

    /**
     * One frame of {@link Hello}: length 1, packet id 0, no payload.
     */
    private static final byte[] HELLO = {1, 0};

    /**
     * One frame of {@link Data}: length 1, packet id 1, no payload.
     */
    private static final byte[] DATA = {1, 1};

    private ExecutorService application;

    private ExecutorService peers;

    @BeforeEach
    void startThreads() {
        this.application = Executors.newFixedThreadPool(4);
        this.peers = Executors.newFixedThreadPool(PEER_THREADS);
    }

    @AfterEach
    void stopThreads() throws InterruptedException {
        this.peers.shutdownNow();
        this.application.shutdownNow();
        assertThat(this.peers.awaitTermination(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
        assertThat(this.application.awaitTermination(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
    }

    /**
     * Who makes the answer and the move.
     */
    enum Answerer {
        /** The listener of the offloaded phase, on the connection's offload thread. */
        OFFLOADED_LISTENER,
        /** A thread of the application's own, to which the listener hands the answer. */
        APPLICATION_THREAD
    }

    @ParameterizedTest
    @EnumSource(Answerer.class)
    void everyPeerThatWaitsForTheAnswerHasItsNextPacketReadInThePhaseBeingEntered(final Answerer answerer)
            throws Exception {
        final BiConsumer<Connection, Runnable> answer = switch (answerer) {
            case OFFLOADED_LISTENER -> (connection, step) -> step.run();
            case APPLICATION_THREAD -> (connection, step) -> this.application.execute(step);
        };
        int served = 0;
        try (Connex.Server server = Connex.server(protocol(),
                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 64,
                (phase, connection) -> (Listener) packet -> {
                    if (packet instanceof Hello) {
                        answer.accept(connection, () -> connection.sendAndRequestPhase(new Welcome(), OPEN));
                    } else {
                        connection.send(new Data());
                    }
                })) {
            final List<Future<Boolean>> outcomes = new ArrayList<>(CONNECTIONS);
            for (int i = 0; i < CONNECTIONS; i++) {
                outcomes.add(this.peers.submit(() -> helloWaitThenData(server.localAddress())));
            }
            for (final Future<Boolean> outcome : outcomes) {
                if (outcome.get(WAIT_SECONDS, TimeUnit.SECONDS)) {
                    served++;
                }
            }
        }
        assertThat(served)
                .as("every peer waited for the answer before it sent its next packet, so every next "
                        + "packet is read in the phase the answer moved the connection into")
                .isEqualTo(CONNECTIONS);
    }

    private static boolean helloWaitThenData(final @NotNull InetSocketAddress address) throws IOException {
        try (Socket socket = new Socket(address.getAddress(), address.getPort())) {
            socket.setTcpNoDelay(true);
            socket.setSoTimeout(WAIT_SECONDS * 1_000);
            final OutputStream out = socket.getOutputStream();
            final InputStream in = socket.getInputStream();
            out.write(HELLO);
            if (in.readNBytes(2).length != 2) {
                return false;
            }
            try {
                out.write(DATA);
                return in.readNBytes(2).length == 2;
            } catch (final IOException refused) {
                return false;
            }
        }
    }

    private static Protocol protocol() {
        return new PacketRegistry()
                .declarePhase(LOGIN, PhaseAttributes.defaults().withDispatchMode(DispatchMode.ORDERED_OFFLOAD))
                .declarePhase(OPEN)
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, OPEN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0, Hello.class, Listener.class, Hello.CODEC)
                .register(LOGIN, PacketDirection.TO_INITIATOR, 0, Welcome.class, Listener.class, Welcome.CODEC)
                .register(OPEN, PacketDirection.TO_ACCEPTOR, 1, Data.class, Listener.class, Data.CODEC)
                .register(OPEN, PacketDirection.TO_INITIATOR, 1, Data.class, Listener.class, Data.CODEC)
                .build();
    }

    interface Listener extends PacketListener {

        void on(Packet<?> packet);
    }

    record Hello() implements Packet<Listener> {

        static final Codec<Hello> CODEC = Codec.decoding(Hello.class, in -> new Hello());

        @Override
        public void write(final @NotNull PacketBuffer out) {
        }

        @Override
        public void handle(final @NotNull Listener listener) {
            listener.on(this);
        }
    }

    record Welcome() implements Packet<Listener> {

        static final Codec<Welcome> CODEC = Codec.decoding(Welcome.class, in -> new Welcome());

        @Override
        public void write(final @NotNull PacketBuffer out) {
        }

        @Override
        public void handle(final @NotNull Listener listener) {
            listener.on(this);
        }
    }

    record Data() implements Packet<Listener> {

        static final Codec<Data> CODEC = Codec.decoding(Data.class, in -> new Data());

        @Override
        public void write(final @NotNull PacketBuffer out) {
        }

        @Override
        public void handle(final @NotNull Listener listener) {
            listener.on(this);
        }
    }
}
