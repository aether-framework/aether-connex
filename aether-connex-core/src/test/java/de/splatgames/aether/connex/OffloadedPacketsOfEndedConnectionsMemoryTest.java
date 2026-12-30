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
import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What the packets of an offloaded phase hold in memory once their connection has ended, while the
 * thread they wait for is still inside a listener call.
 *
 * <p>The pool has one thread, and the listener of the first packet waits on a latch the test opens,
 * so every later packet waits behind it. Each decoded packet is followed through a weak reference to
 * its content; the test keeps no other reference, so a content that is still there after a garbage
 * collection is held by the framework. Nothing here waits for a duration: the test waits for what it
 * needs - a packet decoded, a close seen, a reference cleared - and gives up after a time limit.
 */
@Timeout(value = 180, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class OffloadedPacketsOfEndedConnectionsMemoryTest {

    private static final InetSocketAddress ANY_PORT = new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final int BLOB_ID = 0x00;

    private static final int UNKNOWN_ID = 0x7F;

    private static final int MAX_FRAME_LENGTH = 65_536;

    private static final int BLOB_BYTES = 2_000;

    private static final int WAIT_SECONDS = 60;

    private static final int COLLECTION_WAIT_SECONDS = 10;

    private static final int ENDED_CONNECTIONS = 32;

    private static final int BALLAST_BYTES = 1_048_576;

    /** How a connection with packets waiting comes to its end. */
    enum Ending {
        /** The peer closes its socket. */
        THE_PEER_CLOSES,
        /** The application calls {@code Connection.close()} from a thread of its own. */
        THE_APPLICATION_CLOSES,
        /** The peer sends a packet id the phase does not know, and Connex refuses the connection. */
        CONNEX_REFUSES
    }

    @ParameterizedTest
    @EnumSource(Ending.class)
    void waitingPacketsOfEndedConnectionsAreReleasedWhileTheirThreadIsStillBusy(final @NotNull Ending ending)
            throws Exception {
        final Scene scene = new Scene(PhaseAttributes.defaults(), 6);
        try (scene) {
            scene.keepTheThreadBusy();
            final List<Socket> peers = scene.sendFromEachConnection(6, 4);

            switch (ending) {
                case THE_PEER_CLOSES -> {
                    for (final Socket peer : peers) {
                        peer.close();
                    }
                    scene.awaitEveryClose();
                }
                case THE_APPLICATION_CLOSES -> {
                    for (final Connection connection : scene.connectionsBehindTheBusyOne()) {
                        connection.close();
                    }
                }
                case CONNEX_REFUSES -> {
                    for (final Socket peer : peers) {
                        peer.getOutputStream().write(new byte[]{1, UNKNOWN_ID});
                    }
                    scene.awaitEveryClose();
                }
            }

            assertThat(scene.contentsStillHeld(0))
                    .as("contents of the 24 waiting packets still held after their connections ended")
                    .isEqualTo(0);
            assertThat(scene.delivered()).as("handed to the listener so far").containsExactly("first");

            // The thread comes free and passes the 24 places: none of them reaches the listener, and
            // a connection that comes afterwards is served.
            scene.letTheListenerReturn();
            scene.sendOneMore();
            assertThat(scene.delivered()).containsExactly("first", "one more");
            for (final Socket peer : peers) {
                peer.close();
            }
        }
    }

    /**
     * Each connection's listener holds a block of memory of its own, which stands for whatever an
     * application's listener holds for its connection. Once the connections have ended and the test
     * has let go of them, nothing that waits for the busy thread may still lead to them: the blocks
     * are collected, and the heap in use is back where it was before the connections came.
     */
    @Test
    void endedConnectionsLeaveNothingOfTheirsWaitingForTheBusyThread() throws Exception {
        final Scene scene = new Scene(PhaseAttributes.defaults(), ENDED_CONNECTIONS, BALLAST_BYTES);
        try (scene) {
            scene.keepTheThreadBusy();
            final long before = usedHeapAfterCollecting();
            final List<Socket> peers = scene.sendFromEachConnection(ENDED_CONNECTIONS, 8);
            for (final Socket peer : peers) {
                peer.close();
            }
            scene.awaitEveryClose();
            scene.letGoOfTheConnections();

            // One is left: the connection whose listener call keeps the thread busy.
            final int held = scene.ballastsStillHeld(1);
            final long after = usedHeapAfterCollecting();
            // The measurement itself, for whoever reads the report of this run.
            System.out.printf("Ended connections whose listener is still held: %d of %d. Heap in use: %d bytes "
                    + "before the connections came, %d bytes after they ended.%n",
                    held - 1, ENDED_CONNECTIONS, before, after);
            assertThat(held)
                    .as("listeners still reachable behind the busy thread, of %d ended connections and the "
                            + "busy one; heap in use went from %d to %d bytes", ENDED_CONNECTIONS, before, after)
                    .isEqualTo(1);
            assertThat(after - before)
                    .as("growth of the heap in use over %d ended connections, each with a listener holding "
                            + "%d bytes", ENDED_CONNECTIONS, BALLAST_BYTES)
                    .isLessThan((long) BALLAST_BYTES * ENDED_CONNECTIONS / 4);
            assertThat(scene.delivered()).as("handed to the listener so far").containsExactly("first");

            scene.letTheListenerReturn();
            scene.sendOneMore();
            assertThat(scene.delivered()).containsExactly("first", "one more");
        }
    }

    private static long usedHeapAfterCollecting() {
        final Runtime runtime = Runtime.getRuntime();
        long used = Long.MAX_VALUE;
        for (int round = 0; round < 5; round++) {
            System.gc();
            used = Math.min(used, runtime.totalMemory() - runtime.freeMemory());
        }
        return used;
    }

    @Test
    void aPhaseThatAsksForDeliveryAfterCloseKeepsItsWaitingPacketsAndDeliversThemInOrder() throws Exception {
        final Scene scene = new Scene(PhaseAttributes.defaults().withDeliveryAfterClose(true), 3);
        try (scene) {
            scene.keepTheThreadBusy();
            for (final Socket peer : scene.sendFromEachConnection(3, 2)) {
                peer.close();
            }
            scene.awaitEveryClose();

            assertThat(scene.contentsStillHeld(6))
                    .as("contents of the 6 waiting packets still held after their connections ended")
                    .isEqualTo(6);

            scene.letTheListenerReturn();
            scene.finishOffloadedWork();
            assertThat(scene.delivered()).containsExactly(
                    "first", "c1p0", "c1p1", "c2p0", "c2p1", "c3p0", "c3p1");
        }
    }

    // One server with a pool of one offload thread, and what the test follows on it.
    private static final class Scene implements AutoCloseable {

        private final ConnexChannel connex;

        private final MultiThreadIoEventLoopGroup group = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());

        private final Channel listening;

        private final BlockingQueue<Connection> accepted = new LinkedBlockingQueue<>();

        private final List<Connection> behindTheBusyOne = new ArrayList<>();

        private final List<String> delivered = new CopyOnWriteArrayList<>();

        private final Semaphore decoded = new Semaphore(0);

        private final Semaphore calls = new Semaphore(0);

        private final CountDownLatch listenerMayReturn = new CountDownLatch(1);

        private final CountDownLatch closes;

        private final List<WeakReference<byte[]>> contents = new CopyOnWriteArrayList<>();

        private final ReferenceQueue<byte[]> cleared = new ReferenceQueue<>();

        private final List<WeakReference<byte[]>> ballasts = new CopyOnWriteArrayList<>();

        private Scene(final @NotNull PhaseAttributes attributes, final int connectionsThatEnd)
                throws InterruptedException {
            this(attributes, connectionsThatEnd, 0);
        }

        private Scene(final @NotNull PhaseAttributes attributes, final int connectionsThatEnd,
                      final int ballastBytes) throws InterruptedException {
            this.closes = new CountDownLatch(connectionsThatEnd);
            final Protocol protocol = new PacketRegistry()
                    .declarePhase(LOGIN, attributes.withDispatchMode(DispatchMode.ORDERED_OFFLOAD))
                    .declareInitialPhase(LOGIN)
                    .register(LOGIN, PacketDirection.TO_ACCEPTOR, BLOB_ID, Blob.class, BlobListener.class,
                            new FollowingCodec(this))
                    .build();
            this.connex = ConnexChannel.forOneConnection(protocol, PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
            this.listening = new ServerBootstrap().group(this.group).channel(NioServerSocketChannel.class)
                    .childHandler(new ChannelInitializer<>() {
                        @Override
                        protected void initChannel(final @NotNull Channel channel) {
                            Scene.this.connex.install(channel, (phase, connection) -> {
                                Scene.this.accepted.add(connection);
                                // What this connection's listener holds, followed like the contents.
                                final byte[] ballast = new byte[ballastBytes];
                                Scene.this.ballasts.add(new WeakReference<>(ballast, Scene.this.cleared));
                                return (BlobListener) blob -> {
                                    if (ballast.length != ballastBytes) {
                                        throw new IllegalStateException("The listener lost what it holds.");
                                    }
                                    // The name only: the listener keeps no reference to the packet.
                                    Scene.this.delivered.add(nameOf(blob.content()));
                                    Scene.this.calls.release();
                                    await(Scene.this.listenerMayReturn);
                                };
                            });
                        }
                    })
                    .bind(ANY_PORT).sync().channel();
        }

        // One connection sends one packet, and the listener call for it holds the only thread.
        private void keepTheThreadBusy() throws Exception {
            final Socket first = connect();
            first.getOutputStream().write(frame(new byte[]{0}));
            takeAccepted();
            assertThat(this.calls.tryAcquire(WAIT_SECONDS, TimeUnit.SECONDS)).as("the first call started").isTrue();
        }

        // Each connection in turn sends its packets and is left open, with every packet decoded and
        // waiting behind the busy call.
        private @NotNull List<Socket> sendFromEachConnection(final int connections, final int packets)
                throws Exception {
            final List<Socket> peers = new ArrayList<>();
            for (int connection = 1; connection <= connections; connection++) {
                final Socket peer = connect();
                peers.add(peer);
                for (int packet = 0; packet < packets; packet++) {
                    final byte[] content = new byte[BLOB_BYTES];
                    content[0] = (byte) connection;
                    content[1] = (byte) packet;
                    peer.getOutputStream().write(frame(content));
                }
                final Connection server = takeAccepted();
                server.onClose(closed -> this.closes.countDown());
                this.behindTheBusyOne.add(server);
                assertThat(this.decoded.tryAcquire(packets, WAIT_SECONDS, TimeUnit.SECONDS))
                        .as("every packet of connection %d was decoded", connection).isTrue();
            }
            return peers;
        }

        private @NotNull List<Connection> connectionsBehindTheBusyOne() {
            return this.behindTheBusyOne;
        }

        // Every close has been seen, and the event loop has run what the closes queued on it.
        private void awaitEveryClose() throws InterruptedException {
            assertThat(this.closes.await(WAIT_SECONDS, TimeUnit.SECONDS)).as("every close was seen").isTrue();
            this.group.next().submit(() -> { }).sync();
        }

        // How many of the followed contents are still reachable. Collects until the expected number
        // is left or the time is up, and waits for a cleared reference in between.
        private int contentsStillHeld(final int expected) throws InterruptedException {
            final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(COLLECTION_WAIT_SECONDS);
            while (true) {
                System.gc();
                int held = 0;
                for (final WeakReference<byte[]> content : this.contents) {
                    if (content.get() != null) {
                        held++;
                    }
                }
                if (held == expected || System.nanoTime() >= deadline) {
                    return held;
                }
                this.cleared.remove(100);
            }
        }

        // The test forgets the connections it accepted, so that only the framework can hold them.
        private void letGoOfTheConnections() throws InterruptedException {
            this.behindTheBusyOne.clear();
            this.accepted.clear();
            this.group.next().submit(() -> { }).sync();
        }

        // How many listeners' blocks are still reachable. Collects like contentsStillHeld.
        private int ballastsStillHeld(final int expected) throws InterruptedException {
            final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(COLLECTION_WAIT_SECONDS);
            while (true) {
                System.gc();
                int held = 0;
                for (final WeakReference<byte[]> ballast : this.ballasts) {
                    if (ballast.get() != null) {
                        held++;
                    }
                }
                if (held == expected || System.nanoTime() >= deadline) {
                    return held;
                }
                this.cleared.remove(100);
            }
        }

        private void letTheListenerReturn() {
            this.listenerMayReturn.countDown();
        }

        // A connection that comes after the others have ended, and whose packet is handled.
        private void sendOneMore() throws Exception {
            try (Socket peer = connect()) {
                peer.getOutputStream().write(frame(new byte[]{1}));
                assertThat(this.calls.tryAcquire(WAIT_SECONDS, TimeUnit.SECONDS))
                        .as("the packet of the connection that came afterwards was handled").isTrue();
            }
        }

        private @NotNull List<String> delivered() {
            return List.copyOf(this.delivered);
        }

        private void finishOffloadedWork() throws InterruptedException {
            assertThat(this.connex.shutdownOffloadedDelivery().await(WAIT_SECONDS, TimeUnit.SECONDS))
                    .as("the offload pool finished everything it was handed")
                    .isTrue();
        }

        private @NotNull Socket connect() throws IOException {
            final Socket socket = new Socket();
            socket.connect(this.listening.localAddress(), WAIT_SECONDS * 1000);
            return socket;
        }

        private @NotNull Connection takeAccepted() throws InterruptedException {
            final Connection connection = this.accepted.poll(WAIT_SECONDS, TimeUnit.SECONDS);
            assertThat(connection).as("the server accepted the connection").isNotNull();
            return connection;
        }

        @Override
        public void close() throws InterruptedException {
            this.listenerMayReturn.countDown();
            this.listening.close().sync();
            this.group.shutdownGracefully(0, WAIT_SECONDS, TimeUnit.SECONDS).sync();
            this.connex.shutdownOffloadedDelivery().await(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    // "first" and "one more" for the two packets of one byte, and connection and packet otherwise.
    private static @NotNull String nameOf(final byte @NotNull [] content) {
        if (content.length == 1) {
            return content[0] == 0 ? "first" : "one more";
        }
        return "c" + content[0] + "p" + content[1];
    }

    private static void await(final @NotNull CountDownLatch latch) {
        try {
            if (!latch.await(WAIT_SECONDS, TimeUnit.SECONDS)) {
                throw new IllegalStateException("The listener was never allowed to return.");
            }
        } catch (final InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("The listener was interrupted.", interrupted);
        }
    }

    // The length prefix, a VarInt, and the packet: its id and the blob with its own length.
    private static byte @NotNull [] frame(final byte @NotNull [] content) {
        final ByteBuf body = Unpooled.buffer();
        final ByteBuf whole = Unpooled.buffer();
        try {
            final PacketBuffer packet = PacketBuffer.wrapping(body);
            packet.writeVarInt(BLOB_ID);
            packet.writeByteArray(content);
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

    // Follows the content of every packet of 2,000 bytes it decodes, and says that it decoded one.
    private record FollowingCodec(@NotNull Scene scene) implements Codec<Blob> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Blob value) {
            value.write(buffer);
        }

        @Override
        public @NotNull Blob decode(final @NotNull PacketBuffer buffer) {
            final byte[] content = buffer.readByteArray(MAX_FRAME_LENGTH);
            if (content.length == BLOB_BYTES) {
                this.scene.contents.add(new WeakReference<>(content, this.scene.cleared));
                this.scene.decoded.release();
            }
            return new Blob(content);
        }
    }
}
