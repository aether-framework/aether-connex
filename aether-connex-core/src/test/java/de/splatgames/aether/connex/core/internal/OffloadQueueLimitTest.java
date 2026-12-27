package de.splatgames.aether.connex.core.internal;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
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
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.util.concurrent.EventExecutor;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/**
 * What one connection may have waiting for the listener of an offloaded phase, counted in bytes as
 * well as in packets, and what becomes of the packets that wait when the connection ends.
 *
 * <p>Each test holds the one offload thread in the listener with the first packet, so that every
 * further packet waits; what is then decided - taken, refused, delivered, skipped - is decided by the
 * dispatcher alone.
 */
class OffloadQueueLimitTest {

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final int BLOB_ID = 0x00;

    private static final int LARGEST_BLOB = 1 << 20;

    private static final int WAIT_SECONDS = 60;

    private static final int LARGE = 60_000;

    private final OrderedOffloadDispatcher pool = new OrderedOffloadDispatcher(1);

    private final CountDownLatch releaseTheListener = new CountDownLatch(1);

    private final List<EmbeddedChannel> channels = new ArrayList<>();

    @AfterEach
    void stopEverything() throws Exception {
        this.releaseTheListener.countDown();
        for (final EmbeddedChannel channel : this.channels) {
            channel.finishAndReleaseAll();
        }
        this.pool.shutdownGracefully(0, WAIT_SECONDS, TimeUnit.SECONDS).await(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    @Test
    void largePacketsAreRefusedWithAC4013OnceTheirBytesPassTheDefaultLimitLongBeforeThePacketLimit()
            throws Exception {
        final Fixture fixture = fixture(PhaseAttributes.defaults().withDispatchMode(DispatchMode.ORDERED_OFFLOAD));
        fixture.holdTheListener();

        final int taken = feedUntilRefused(fixture, LARGE, 200);

        assertThat(taken)
                .as("as many 60,000-byte frames as fit into one mebibyte beside the frame in the listener, "
                        + "whose bytes count until the listener returns")
                .isEqualTo((PhaseAttributes.DEFAULT_OFFLOAD_QUEUE_LIMIT - frameLength(1)) / frameLength(LARGE));
        assertRefusedWithAC4013(fixture, "bytes");
    }

    @Test
    void theLimitAPhaseDeclaresIsExactAndCountsTheWholeFrame() throws Exception {
        final int frame = frameLength(300);
        final Fixture fixture = fixture(PhaseAttributes.defaults()
                .withDispatchMode(DispatchMode.ORDERED_OFFLOAD)
                .withOffloadQueueLimit(frameLength(1) + 3 * frame));
        fixture.holdTheListener();

        final int taken = feedUntilRefused(fixture, 300, 100);

        assertThat(taken).as("three frames fit the limit exactly, the fourth would pass it").isEqualTo(3);
        assertRefusedWithAC4013(fixture, "allows " + (frameLength(1) + 3 * frame) + " bytes");
    }

    @Test
    void aFrameLargerThanTheLimitIsTakenWhileNothingWaits() throws Exception {
        final Fixture fixture = fixture(PhaseAttributes.defaults()
                .withDispatchMode(DispatchMode.ORDERED_OFFLOAD)
                .withOffloadQueueLimit(100));

        fixture.read(1_000);
        fixture.listener.firstReached.await(WAIT_SECONDS, TimeUnit.SECONDS);
        fixture.read(1_000);

        assertThat(fixture.dispatcher.refused())
                .as("the first frame came while nothing waited and was taken; the second would wait "
                        + "behind it, whose bytes count until its listener returns, and is refused")
                .isTrue();
        assertRefusedWithAC4013(fixture, "allows 100 bytes");
        assertThat(fixture.listener.heard()).containsExactly(1_000);
    }

    @Test
    void handledAndSkippedPacketsGiveTheirPlacesAndBytesBack() throws Exception {
        final Fixture fixture = fixture(PhaseAttributes.defaults().withDispatchMode(DispatchMode.ORDERED_OFFLOAD));
        fixture.holdTheListener();
        for (int packet = 0; packet < 5; packet++) {
            fixture.read(1_000);
        }
        assertThat(fixture.backlog.pendingBytes()).isEqualTo(frameLength(1) + 5L * frameLength(1_000));

        this.releaseTheListener.countDown();
        quiesce(fixture.executor);

        assertThat(fixture.backlog.pending()).isZero();
        assertThat(fixture.backlog.pendingBytes()).isZero();
        assertThat(fixture.listener.heard()).hasSize(6);
    }

    @Test
    void packetsThatWaitWhenThePeerClosesTheChannelAreSkipped() throws Exception {
        final Fixture fixture = fixture(PhaseAttributes.defaults().withDispatchMode(DispatchMode.ORDERED_OFFLOAD));
        fixture.holdTheListener();
        for (int packet = 0; packet < 5; packet++) {
            fixture.read(10 + packet);
        }

        fixture.channel.close();
        this.releaseTheListener.countDown();
        quiesce(fixture.executor);

        assertThat(fixture.listener.heard())
                .as("the call that was running finishes; the five that waited are not made")
                .containsExactly(1);
        assertThat(fixture.backlog.pendingBytes()).isZero();
        assertThat(fixture.backlog.pending()).isZero();
    }

    @Test
    void packetsThatWaitWhenAConnectionIsRefusedForItsBacklogAreSkipped() throws Exception {
        final Fixture fixture = fixture(PhaseAttributes.defaults()
                .withDispatchMode(DispatchMode.ORDERED_OFFLOAD)
                .withOffloadQueueLimit(4 * frameLength(LARGE)));
        fixture.holdTheListener();
        feedUntilRefused(fixture, LARGE, 100);
        assertRefusedWithAC4013(fixture, "bytes");

        this.releaseTheListener.countDown();
        quiesce(fixture.executor);

        assertThat(fixture.listener.heard())
                .as("the refusal ended the connection, so what waited behind the running call is not handled")
                .containsExactly(1);
    }

    @Test
    void packetsThatWaitWhenTheApplicationEndsTheConnectionFromAnotherThreadAreSkipped() throws Exception {
        final Fixture fixture = fixture(PhaseAttributes.defaults().withDispatchMode(DispatchMode.ORDERED_OFFLOAD));
        fixture.holdTheListener();
        for (int packet = 0; packet < 5; packet++) {
            fixture.read(10 + packet);
        }

        // What the connection's close does, from whichever thread the application calls it on.
        fixture.backlog.end();
        this.releaseTheListener.countDown();
        quiesce(fixture.executor);

        assertThat(fixture.listener.heard()).containsExactly(1);
        assertThat(fixture.channel.isOpen())
                .as("ending the backlog only decides what waits; closing is the connection's business")
                .isTrue();
    }

    @Test
    void aPhaseThatAsksForDeliveryAfterCloseStillGetsEveryPacketThatWaited() throws Exception {
        final Fixture fixture = fixture(PhaseAttributes.defaults()
                .withDispatchMode(DispatchMode.ORDERED_OFFLOAD)
                .withDeliveryAfterClose(true));
        fixture.holdTheListener();
        for (int packet = 0; packet < 5; packet++) {
            fixture.read(10 + packet);
        }

        fixture.channel.close();
        this.releaseTheListener.countDown();
        quiesce(fixture.executor);

        assertThat(fixture.listener.heard()).containsExactly(1, 10, 11, 12, 13, 14);
        assertThat(fixture.backlog.pendingBytes()).isZero();
    }

    @Test
    void manyShortConnectionsOnOneThreadCostOneListenerCallEachOnlyWhileTheyAreOpen() throws Exception {
        final EventExecutor shared = this.pool.forConnection();
        final Fixture holder = fixture(PhaseAttributes.defaults().withDispatchMode(DispatchMode.ORDERED_OFFLOAD),
                shared);
        holder.holdTheListener();
        final List<Fixture> gone = new ArrayList<>();
        for (int connection = 0; connection < 500; connection++) {
            final Fixture shortLived = fixture(
                    PhaseAttributes.defaults().withDispatchMode(DispatchMode.ORDERED_OFFLOAD), shared);
            shortLived.read(19);
            shortLived.channel.close();
            gone.add(shortLived);
        }
        final Fixture honest = fixture(PhaseAttributes.defaults().withDispatchMode(DispatchMode.ORDERED_OFFLOAD),
                shared);
        honest.read(19);

        this.releaseTheListener.countDown();
        quiesce(shared);

        assertThat(gone).as("no connection that had already gone reached its listener")
                .allSatisfy(connection -> assertThat(connection.listener.heard()).isEmpty());
        assertThat(honest.listener.heard()).containsExactly(19);
    }

    private static void assertRefusedWithAC4013(final @NotNull Fixture fixture, final @NotNull String saying) {
        assertThat(fixture.dispatcher.refused()).isTrue();
        assertThat(fixture.channel.isOpen()).isFalse();
        final Throwable reported = catchThrowable(fixture.channel::checkException);
        assertThat(reported).isInstanceOf(ProtocolViolationException.class).hasMessageContaining(saying);
        assertThat(((ProtocolViolationException) reported).code()).isEqualTo(Diagnostics.OFFLOAD_BACKLOG_TOO_LONG);
    }

    private static int feedUntilRefused(final @NotNull Fixture fixture, final int size, final int atMost) {
        int taken = 0;
        while (taken < atMost) {
            fixture.read(size);
            if (fixture.dispatcher.refused()) {
                return taken;
            }
            taken++;
        }
        return taken;
    }

    private static int frameLength(final int size) {
        final ByteBuf frame = frame(size);
        try {
            return frame.readableBytes();
        } finally {
            frame.release();
        }
    }

    // A no-op behind the work on the same serial executor: it runs once every task handed to it
    // before has run.
    private static void quiesce(final @NotNull EventExecutor executor) throws Exception {
        executor.submit(() -> null).get(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    private @NotNull Fixture fixture(final @NotNull PhaseAttributes attributes) {
        return fixture(attributes, this.pool.forConnection());
    }

    private @NotNull Fixture fixture(final @NotNull PhaseAttributes attributes, final @NotNull EventExecutor executor) {
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN, attributes)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, BLOB_ID, Blob.class, BlobListener.class, new BlobCodec())
                .build();
        final ProtocolTable table = ProtocolTables.of(protocol);
        final Holding listener = new Holding(this.releaseTheListener);
        final OrderedOffloadDispatcher.Backlog backlog = new OrderedOffloadDispatcher.Backlog();
        final PacketDispatcher dispatcher = new PacketDispatcher(table, protocol, PacketDirection.TO_ACCEPTOR,
                new PacketListener[] {listener}, LOGIN, executor, backlog);
        final EmbeddedChannel channel = new EmbeddedChannel(dispatcher);
        this.channels.add(channel);
        return new Fixture(channel, dispatcher, channel.pipeline().context(dispatcher), listener, backlog, executor);
    }

    // Direct rather than heap, so that the leak detector sees a frame the dispatcher fails to release.
    private static @NotNull ByteBuf frame(final int size) {
        final ByteBuf frame = Unpooled.directBuffer();
        final PacketBuffer written = PacketBuffer.wrapping(frame);
        written.writeVarInt(BLOB_ID);
        written.writeByteArray(new byte[size]);
        return frame;
    }

    private record Fixture(EmbeddedChannel channel, PacketDispatcher dispatcher, ChannelHandlerContext context,
                           Holding listener, OrderedOffloadDispatcher.Backlog backlog, EventExecutor executor) {

        void read(final int size) {
            this.dispatcher.channelRead(this.context, frame(size));
        }

        // The first packet, of one byte, occupies the one thread until the test lets it go.
        void holdTheListener() throws InterruptedException {
            read(1);
            assertThat(this.listener.firstReached.await(WAIT_SECONDS, TimeUnit.SECONDS))
                    .as("the thread has to be occupied before anything can wait behind it")
                    .isTrue();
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
            return new Blob(buffer.readByteArray(LARGEST_BLOB));
        }
    }

    // Records the size of every blob it is handed, and holds the thread in the first call until the
    // test lets it go.
    private static final class Holding implements BlobListener {

        private final List<Integer> heard = Collections.synchronizedList(new ArrayList<>());

        private final CountDownLatch firstReached = new CountDownLatch(1);

        private final CountDownLatch release;

        private Holding(final @NotNull CountDownLatch release) {
            this.release = release;
        }

        @Override
        public void onBlob(final @NotNull Blob blob) {
            this.heard.add(blob.content().length);
            if (this.firstReached.getCount() > 0) {
                this.firstReached.countDown();
                try {
                    if (!this.release.await(WAIT_SECONDS, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("The listener was never released.");
                    }
                } catch (final InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("The listener was interrupted.", interrupted);
                }
            }
        }

        private @NotNull List<Integer> heard() {
            synchronized (this.heard) {
                return List.copyOf(this.heard);
            }
        }
    }
}
