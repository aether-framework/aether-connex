package de.splatgames.aether.connex.core.internal;

import com.code_intelligence.jazzer.junit.FuzzTest;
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
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.util.concurrent.EventExecutor;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

// Arbitrary bytes read as a queue limit, a run of frame sizes and a moment the connection ends. The
// first frame holds the one offload thread, every later one waits, and the rule is checked against a
// model of it: a frame is refused exactly when something waits and its bytes would take the waiting
// bytes past the limit; once the connection has ended, by the refusal or by a close, nothing that
// waited reaches the listener; every frame is released; and every place and byte is given back.
class OffloadQueueAccountingFuzzTest {

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final int BLOB_ID = 0x00;

    private static final int LARGEST_BLOB = 1023;

    private static final int MOST_FRAMES = 64;

    private static final int WAIT_SECONDS = 60;

    private static final long SEED = 0x0FF1_0ADL;

    private static final int SEEDED_ROUNDS = 300;

    private static final OrderedOffloadDispatcher POOL = new OrderedOffloadDispatcher(1);

    private static final EventExecutor THREAD = POOL.forConnection();

    @AfterAll
    static void stopTheThread() throws InterruptedException {
        POOL.shutdownGracefully(0, WAIT_SECONDS, TimeUnit.SECONDS).await(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    @FuzzTest(maxDuration = "30s")
    void whatWaitsIsBoundedByItsBytesAndNothingThatWaitedOutlivesTheConnection(final byte @NotNull [] data)
            throws Exception {
        runOne(data);
    }

    @Test
    void theRuleHoldsForSeededRuns() throws Exception {
        final Random random = new Random(SEED);
        for (int round = 0; round < SEEDED_ROUNDS; round++) {
            final byte[] data = new byte[random.nextInt(2 * MOST_FRAMES + 4)];
            random.nextBytes(data);
            runOne(data);
        }
    }

    private static void runOne(final byte @NotNull [] data) throws Exception {
        if (data.length < 3) {
            return;
        }
        final int limit = 1 + (((data[0] & 0xFF) << 8 | (data[1] & 0xFF)) & 0x0FFF);
        final int closeAfter = data[2] & 0xFF;
        final List<Integer> sizes = new ArrayList<>();
        for (int at = 3; at + 1 < data.length && sizes.size() < MOST_FRAMES; at += 2) {
            sizes.add(((data[at] & 0xFF) << 8 | (data[at + 1] & 0xFF)) & LARGEST_BLOB);
        }
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN, PhaseAttributes.defaults()
                        .withDispatchMode(DispatchMode.ORDERED_OFFLOAD)
                        .withOffloadQueueLimit(limit))
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, BLOB_ID, Blob.class, BlobListener.class, new BlobCodec())
                .build();
        final CountDownLatch release = new CountDownLatch(1);
        final CountDownLatch holding = new CountDownLatch(1);
        final AtomicInteger heard = new AtomicInteger();
        final BlobListener listener = blob -> {
            if (heard.getAndIncrement() == 0) {
                holding.countDown();
                await(release);
            }
        };
        final OrderedOffloadDispatcher.Backlog backlog = new OrderedOffloadDispatcher.Backlog();
        final PacketDispatcher dispatcher = new PacketDispatcher(ProtocolTables.of(protocol), protocol,
                PacketDirection.TO_ACCEPTOR, new PacketListener[] {listener}, LOGIN, THREAD, backlog);
        final EmbeddedChannel channel = new EmbeddedChannel(dispatcher);
        final String input = HexFormat.of().formatHex(data);
        try {
            long waiting = read(channel, 0);
            assertThat(holding.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
            int taken = 0;
            boolean refusedByTheModel = false;
            boolean closed = false;
            for (int index = 0; index < sizes.size(); index++) {
                if (index == closeAfter) {
                    channel.close();
                    closed = true;
                    break;
                }
                final long length = frameLength(sizes.get(index));
                refusedByTheModel = waiting > 0 && waiting + length > limit;
                read(channel, sizes.get(index));
                assertThat(dispatcher.refused()).as("refused as the model says, for %s", input)
                        .isEqualTo(refusedByTheModel);
                if (refusedByTheModel) {
                    break;
                }
                waiting += length;
                taken++;
            }
            if (refusedByTheModel) {
                final Throwable reported = catchThrowable(channel::checkException);
                assertThat(reported).isInstanceOf(ProtocolViolationException.class);
                assertThat(((ProtocolViolationException) reported).code())
                        .isEqualTo(Diagnostics.OFFLOAD_BACKLOG_TOO_LONG);
            } else {
                // An ended connection gives back at once what waited behind the listener call.
                assertThat(backlog.pendingBytes()).as("the bytes waiting, for %s", input)
                        .isEqualTo(closed ? frameLength(0) : waiting);
            }

            release.countDown();
            THREAD.submit(() -> null).get(WAIT_SECONDS, TimeUnit.SECONDS);

            final int expected = refusedByTheModel || closed ? 1 : 1 + taken;
            assertThat(heard.get()).as("the listener calls, for %s", input).isEqualTo(expected);
            assertThat(backlog.pending()).as("places given back, for %s", input).isZero();
            assertThat(backlog.pendingBytes()).as("bytes given back, for %s", input).isZero();
        } finally {
            release.countDown();
            channel.finishAndReleaseAll();
        }
    }

    // Reads one frame and returns its length; fails if the dispatcher kept it.
    private static long read(final @NotNull EmbeddedChannel channel, final int size) {
        final ByteBuf frame = frame(size);
        final int length = frame.readableBytes();
        channel.pipeline().fireChannelRead(frame);
        assertThat(frame.refCnt()).as("the frame is released").isZero();
        return length;
    }

    private static long frameLength(final int size) {
        final ByteBuf frame = frame(size);
        try {
            return frame.readableBytes();
        } finally {
            frame.release();
        }
    }

    private static @NotNull ByteBuf frame(final int size) {
        final ByteBuf frame = Unpooled.directBuffer();
        final PacketBuffer written = PacketBuffer.wrapping(frame);
        written.writeVarInt(BLOB_ID);
        written.writeByteArray(new byte[size]);
        return frame;
    }

    private static void await(final @NotNull CountDownLatch latch) {
        try {
            if (!latch.await(WAIT_SECONDS, TimeUnit.SECONDS)) {
                throw new IllegalStateException("The listener was never released.");
            }
        } catch (final InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("The listener was interrupted.", interrupted);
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
}
