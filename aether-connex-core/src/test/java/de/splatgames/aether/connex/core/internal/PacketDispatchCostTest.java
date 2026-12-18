package de.splatgames.aether.connex.core.internal;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.core.internal.jfr.CostRecordingSupport;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.embedded.EmbeddedChannel;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

// What one packet costs. Measured with jdk.ThreadAllocationStatistics, the instrument
// aether-connex-api's PacketBufferViewCostTest built, on one named thread with the counter sampled
// either side of the work. Heap buffers on purpose: at PARANOID the leak detector's own trace
// records cost about 2208 bytes a read, which is two orders of magnitude above the object this test
// is looking for.
//
//   mvn -pl aether-connex-core -am test -Dtest=PacketDispatchCostTest
//
//                                            bytes a packet
//   dispatch, default JVM                          16.02
//   dispatch, -XX:-DoEscapeAnalysis                32.02
//   dispatch with the body of dispatch() emptied    0.02   <- the measurement failing
//
// The packet is a record over one int, so sixteen bytes of it are the packet itself and the rest is
// the view the id is read through - sixteen more when C2 cannot inline PacketBuffer's VarInt read
// into the dispatch and nothing when it can, which is not this class's to choose and is the whole
// of what PacketBufferViewCostTest measures. Both bounds below are therefore asserted rather than a
// single ceiling: the floor is what an emptied dispatch fails, because a dispatch that decodes
// nothing allocates nothing, and it was read at 0.02 with the body of PacketDispatcher.dispatch
// deleted. The listener stores the packet in a static field so that the packet genuinely escapes
// and C2 cannot scalar-replace the one object this test insists on seeing.
class PacketDispatchCostTest {

    private static final int PACKETS = 2_000_000;

    private static final int WARMUP_PACKETS = 400_000;

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final int MESSAGE_ID = 0x05;

    // A record over one int: twelve bytes of header and four of payload on a 64-bit JVM with
    // compressed references. The floor is a little under that so a different header layout does not
    // turn a passing measurement into a failing one, and an emptied dispatch is three orders of
    // magnitude below it.
    private static final double THE_PACKET = 12.0d;

    // The packet and the view, plus one whole extra object of headroom. Chosen from the two objects
    // the path is allowed to allocate rather than worked backward from a reading: sixteen for the
    // record, sixteen for the view when it is not scalar-replaced, sixteen of slack. Anything above
    // it is a third object per packet, which is what this bound exists to notice.
    //
    // What it does not catch: the reading above this constant is 16.02 bytes a packet on a default
    // JVM, so this ceiling leaves roughly thirty-two bytes of slack over what a passing run actually
    // measures. One extra small escaping object per dispatch - an int[1], for instance - adds about
    // twenty-four bytes and still passes underneath this number. A green result here says "no more
    // than one extra object's worth of headroom above the packet and its view", not "nothing else is
    // allocated"; only the 16.02 figure recorded above, on the JVM and JIT state this file happened
    // to run under, says that, and it is a measurement rather than a promise this ceiling enforces.
    // The floor is what actually enforces "the body still does the work": emptying dispatch's body
    // drops the reading to 0.02 and fails it. This ceiling is deliberately left with that much slack
    // rather than tightened to the last reading, because tightening it to what one run happened to
    // measure is exactly the flaky gate this project refuses to build: a ceiling resting on JIT
    // behavior that is not this class's to control.
    private static final double THE_PACKET_AND_THE_VIEW_AND_SLACK = 48.0d;

    static Packet<?> delivered;

    static long guard;

    @Test
    void dispatchingOnePacketAllocatesThePacketAndNothingElseThatOutlivesTheCall() throws Exception {
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, MESSAGE_ID,
                        Message.class, MessageListener.class, new MessageCodec())
                .build();
        final ProtocolTable table = ProtocolTables.of(protocol);
        final Holder holder = new Holder();
        final PacketDispatcher dispatcher = new PacketDispatcher(table, protocol,
                PacketDirection.TO_ACCEPTOR, new PacketListener[]{holder}, LOGIN);
        final EmbeddedChannel channel = new EmbeddedChannel(dispatcher);
        final ChannelHandlerContext context = channel.pipeline().context(dispatcher);
        // Heap rather than direct: see the note above on what the leak detector costs per read. The
        // frame is retained before each dispatch and released by the dispatcher, so one buffer
        // serves every call and neither the retain nor the release allocates.
        final ByteBuf frame = Unpooled.buffer(8);
        final PacketBuffer written = PacketBuffer.wrapping(frame);
        written.writeVarInt(MESSAGE_ID);
        written.writeVarInt(0x2A);
        final int frameLength = frame.readableBytes();
        try {
            warmUp(() -> dispatchOnce(dispatcher, context, frame));

            final double perPacket = bytesPerPacket(() -> repeat(() -> dispatchOnce(dispatcher, context, frame)));

            assertThat(holder.received)
                    .as("every one of those calls has to have decoded a packet and handed it over; "
                            + "a dispatch that did nothing would allocate nothing and pass a "
                            + "ceiling on its own")
                    .isEqualTo(PACKETS + WARMUP_PACKETS);
            assertThat(frame.refCnt())
                    .as("the retain before each call and the dispatcher's own release cancel out, "
                            + "so a leak here is a release this handler skipped")
                    .isOne();
            assertThat(frame.readerIndex())
                    .as("the last call read the id and then the body off the frame; a dispatch with "
                            + "nothing in it leaves the reader index where the call found it")
                    .isEqualTo(frameLength);
            assertThat(perPacket)
                    .as("a dispatch that decoded nothing allocates nothing, so this floor is what "
                            + "empties out when the body of dispatch does")
                    .isGreaterThanOrEqualTo(THE_PACKET);
            assertThat(perPacket)
                    .as("the packet and the view it is read through are the whole of what a "
                            + "delivered packet may cost; a third object per packet is what this "
                            + "bound is for")
                    .isLessThanOrEqualTo(THE_PACKET_AND_THE_VIEW_AND_SLACK);
        } finally {
            frame.release();
            channel.finishAndReleaseAll();
        }
    }

    private static void dispatchOnce(final @NotNull PacketDispatcher dispatcher,
                                     final @NotNull ChannelHandlerContext context,
                                     final @NotNull ByteBuf frame) {
        frame.readerIndex(0);
        frame.retain();
        dispatcher.channelRead(context, frame);
    }

    private static void warmUp(final @NotNull Runnable work) {
        for (int packet = 0; packet < WARMUP_PACKETS; packet++) {
            work.run();
        }
    }

    private static void repeat(final @NotNull Runnable work) {
        for (int packet = 0; packet < PACKETS; packet++) {
            work.run();
        }
        guard++;
    }

    private static double bytesPerPacket(final @NotNull Runnable work) throws Exception {
        final String threadName = "dispatch-cost";
        final Path recorded = Files.createTempFile("dispatch-cost", ".jfr");
        try {
            try (Recording recording = CostRecordingSupport.newAllocationCounter()) {
                recording.start();
                final Thread worker = new Thread(() -> {
                    sleepSoThatTheCounterIsSampledOnBothSidesOfTheWork();
                    work.run();
                    sleepSoThatTheCounterIsSampledOnBothSidesOfTheWork();
                }, threadName);
                worker.start();
                worker.join();
                recording.stop();
                recording.dump(recorded);
            }
            final double perPacket = allocatedBy(threadName, recorded) / (double) PACKETS;
            System.out.printf("dispatch cost: %.4f bytes a packet over %d packets%n", perPacket, PACKETS);
            return perPacket;
        } finally {
            Files.deleteIfExists(recorded);
        }
    }

    private static long allocatedBy(final @NotNull String threadName, final @NotNull Path recorded) throws Exception {
        long lowest = Long.MAX_VALUE;
        long highest = Long.MIN_VALUE;
        int samples = 0;
        try (RecordingFile file = new RecordingFile(recorded)) {
            while (file.hasMoreEvents()) {
                final RecordedEvent event = file.readEvent();
                if (event.getThread("thread") == null
                        || !threadName.equals(event.getThread("thread").getJavaName())) {
                    continue;
                }
                final long allocated = event.getLong("allocated");
                lowest = Math.min(lowest, allocated);
                highest = Math.max(highest, allocated);
                samples++;
            }
        }
        assertThat(samples)
                .as("the counter has to be sampled on both sides of the work for the delta to mean anything")
                .isGreaterThan(1);
        return highest - lowest;
    }

    private static void sleepSoThatTheCounterIsSampledOnBothSidesOfTheWork() {
        try {
            Thread.sleep(500);
        } catch (final InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("The measurement thread was interrupted.", interrupted);
        }
    }

    interface MessageListener extends PacketListener {

        void onMessage(Message packet);
    }

    record Message(int value) implements Packet<MessageListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            buffer.writeVarInt(this.value);
        }

        @Override
        public void handle(final @NotNull MessageListener listener) {
            listener.onMessage(this);
        }
    }

    record MessageCodec() implements Codec<Message> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Message value) {
            value.write(buffer);
        }

        @Override
        public @NotNull Message decode(final @NotNull PacketBuffer buffer) {
            return new Message(buffer.readVarInt());
        }
    }

    // Publishes the packet where the compiler cannot follow it, so the one object this measurement
    // insists on seeing cannot be scalar-replaced out of the reading.
    static final class Holder implements MessageListener {

        long received;

        @Override
        public void onMessage(final Message packet) {
            delivered = packet;
            this.received++;
        }
    }
}
