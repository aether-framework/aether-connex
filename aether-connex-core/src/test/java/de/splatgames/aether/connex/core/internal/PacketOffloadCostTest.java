package de.splatgames.aether.connex.core.internal;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.DispatchMode;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseAttributes;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.core.internal.jfr.CostRecordingSupport;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.util.concurrent.EventExecutor;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

// What offloading one packet costs the thread that reads it, beside what the packet itself costs.
// Measured with jdk.ThreadAllocationStatistics, the instrument aether-connex-api's
// PacketBufferViewCostTest built, on one named thread with the counter sampled either side of the
// work. Heap buffers on purpose: at PARANOID the leak detector's own trace records cost about 2208
// bytes a read, two orders of magnitude above the objects this test is looking for.
//
//   mvn -pl aether-connex-core -am test -Dtest=PacketOffloadCostTest
//
//                                        this class alone   with the module   no escape analysis
//   the dispatcher in an EVENT_LOOP phase             16.17             32.17                32.17
//   the same one in an ORDERED_OFFLOAD phase          72.00             88.00                88.01
//   the difference the handover costs                 55.83             55.83                55.83
//
// The three columns are what make the difference a figure rather than a guess. The inline route
// moves by sixteen bytes between them and the handover does not move at all. Those sixteen are the
// view the id is read through, which C2 scalar-replaces when this class runs on its own and
// allocates when it does not - either because escape analysis was turned off, or because
// PacketBuffer's VarInt read has already been compiled on its own and stopped being inlined into
// the dispatch, which is what the whole module's test run does to it. Nothing in this framework
// decides which of those happens, and PacketBufferViewCostTest in aether-connex-api is where that
// is measured rather than argued.
//
// The 55.83 that never moves is the handover: the task the executor is handed, which carries four
// references and so weighs thirty-two bytes, and the twenty-four-byte node Netty's own queue puts it
// in. Both leave the thread that made them by construction, so no compiler was ever going to remove
// either, and that is why this figure is the same in all three columns. It reads a sixth of a byte
// under fifty-six because a measurement over 200,000 packets divides the measuring thread's own
// start-up into every one of them, which is the same reason the inline column reads a sixth of a
// byte over sixteen.
class PacketOffloadCostTest {

    private static final int PACKETS = 200_000;

    private static final int WARMUP_PACKETS = 50_000;

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final PhaseId PLAY = PhaseId.of("play");

    private static final int MESSAGE_ID = 0x05;

    private static final int WAIT_SECONDS = 120;

    // How far ahead of the offload thread this one is allowed to get, and how far it lets that lead
    // fall back before handing over again. The executor's queue has a maximum and refuses a handover
    // past it, so a reading thread in a tight loop with nothing else to do would end this connection
    // rather than measure it; both numbers are well inside that maximum, and the queue never empties
    // between them, which is the regime this figure is read in.
    private static final int LEAD_PACKETS = 4096;

    private static final int LEAD_TO_FALL_BACK_TO = 2048;

    // The packet, a record over one int: twelve bytes of header and four of payload on a 64-bit JVM
    // with compressed references. The floor is a little under that so a different header layout does
    // not turn a passing measurement into a failing one.
    private static final double THE_PACKET = 12.0d;

    // The packet and the view the id is read through, plus one whole extra object of headroom - the
    // same bound PacketDispatchCostTest holds the inline path to, restated here because this test
    // measures that path too and would otherwise assert nothing about it.
    private static final double THE_PACKET_AND_THE_VIEW_AND_SLACK = 48.0d;

    // What the handover may add: the task and the queue node it goes into. Below the floor means the
    // packet never crossed a thread boundary at all - which is what deleting the routing looks like
    // from here, since an inline delivery allocates neither.
    private static final double THE_TASK_AND_THE_NODE_AT_LEAST = 24.0d;

    private static final double THE_TASK_AND_THE_NODE_AND_SLACK = 96.0d;

    static Packet<?> delivered;

    static long guard;

    private static long handedOverOffLoop;

    private static long receivedBeforeOffloading;

    @Test
    void offloadingOnePacketCostsTheTaskAndTheQueueNodeAndTheInlinePathPaysNeither() throws Exception {
        final Protocol protocol = new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY, PhaseAttributes.defaults().withDispatchMode(DispatchMode.ORDERED_OFFLOAD))
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, MESSAGE_ID,
                        Message.class, MessageListener.class, new MessageCodec())
                .register(PLAY, PacketDirection.TO_ACCEPTOR, MESSAGE_ID,
                        Message.class, MessageListener.class, new MessageCodec())
                .build();
        final ProtocolTable table = ProtocolTables.of(protocol);
        final Holder holder = new Holder();
        final OrderedOffloadDispatcher pool = new OrderedOffloadDispatcher(1);
        final EventExecutor executor = pool.forConnection();
        final PacketDispatcher dispatcher = new PacketDispatcher(table, protocol,
                PacketDirection.TO_ACCEPTOR, new PacketListener[]{holder, holder}, LOGIN, executor);
        final EmbeddedChannel channel = new EmbeddedChannel(dispatcher);
        final ChannelHandlerContext context = channel.pipeline().context(dispatcher);
        // Heap rather than direct: see the note above on what the leak detector costs per read. The
        // frame is retained before each dispatch and released by the dispatcher, so one buffer
        // serves every call and neither the retain nor the release allocates.
        final ByteBuf frame = Unpooled.buffer(8);
        final PacketBuffer written = PacketBuffer.wrapping(frame);
        written.writeVarInt(MESSAGE_ID);
        written.writeVarInt(0x2A);
        try {
            warmUp(() -> dispatchOnce(dispatcher, context, frame));
            final double inline = bytesPerPacket("inline-dispatch-cost",
                    () -> repeat(() -> dispatchOnce(dispatcher, context, frame)));

            dispatcher.enterPhase(PLAY);
            // Read here rather than at zero: the inline half above delivered before each of its
            // calls returned, so this is exactly what the offloaded half starts from.
            receivedBeforeOffloading = holder.received;
            final Runnable offloadOne = () -> offloadOneWithoutOutrunningTheQueue(dispatcher, context,
                    frame, holder);
            warmUp(offloadOne);
            final double offloaded = bytesPerPacket("offload-dispatch-cost", () -> repeat(offloadOne));

            assertThat(pool.shutdownGracefully().await(WAIT_SECONDS, TimeUnit.SECONDS))
                    .as("the packets handed to the pool have to have been handled before the count "
                            + "below says how many of them arrived")
                    .isTrue();
            assertThat(holder.received)
                    .as("every one of those calls has to have decoded a packet and handed it over, "
                            + "on both routes; a dispatch that did nothing would allocate nothing "
                            + "and pass a ceiling on its own")
                    .isEqualTo(2L * (PACKETS + WARMUP_PACKETS));
            assertThat(dispatcher.refused())
                    .as("a connection the queue's maximum refused mid-run would stop decoding, and "
                            + "every figure below it would be the cost of doing nothing")
                    .isFalse();
            assertThat(inline)
                    .as("a dispatch that decoded nothing allocates nothing, so this floor is what "
                            + "empties out when the body of dispatch does")
                    .isGreaterThanOrEqualTo(THE_PACKET);
            assertThat(inline)
                    .as("the inline route pays for the packet and the view it is read through and "
                            + "nothing the offloaded route added; a task allocated for every packet "
                            + "whatever its phase declared is what this bound is for")
                    .isLessThanOrEqualTo(THE_PACKET_AND_THE_VIEW_AND_SLACK);
            assertThat(offloaded - inline)
                    .as("an offloaded packet crosses a thread boundary in an object, and an object "
                            + "that crosses one cannot be optimized away; a difference below this "
                            + "means the packet was handled inline after all")
                    .isGreaterThanOrEqualTo(THE_TASK_AND_THE_NODE_AT_LEAST);
            assertThat(offloaded - inline)
                    .as("the task and the queue node Netty puts it in are the whole of what the "
                            + "handover may cost the reading thread; a third object per offloaded "
                            + "packet is what this bound is for")
                    .isLessThanOrEqualTo(THE_TASK_AND_THE_NODE_AND_SLACK);
        } finally {
            frame.release();
            channel.finishAndReleaseAll();
            pool.shutdownGracefully().await(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    private static void dispatchOnce(final @NotNull PacketDispatcher dispatcher,
                                     final @NotNull ChannelHandlerContext context,
                                     final @NotNull ByteBuf frame) {
        frame.readerIndex(0);
        frame.retain();
        dispatcher.channelRead(context, frame);
    }

    // A real connection is paced by its socket; this one is paced by nothing, so it would fill the
    // executor's queue and be refused. Waiting on the count the listener keeps allocates nothing on
    // this thread, which is the thread being measured.
    private static void offloadOneWithoutOutrunningTheQueue(final @NotNull PacketDispatcher dispatcher,
                                                            final @NotNull ChannelHandlerContext context,
                                                            final @NotNull ByteBuf frame,
                                                            final @NotNull Holder holder) {
        dispatchOnce(dispatcher, context, frame);
        handedOverOffLoop++;
        if (outstanding(holder) < LEAD_PACKETS) {
            return;
        }
        while (outstanding(holder) > LEAD_TO_FALL_BACK_TO) {
            Thread.onSpinWait();
        }
    }

    private static long outstanding(final @NotNull Holder holder) {
        return handedOverOffLoop - (holder.received - receivedBeforeOffloading);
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

    private static double bytesPerPacket(final @NotNull String threadName, final @NotNull Runnable work)
            throws Exception {
        final Path recorded = Files.createTempFile(threadName, ".jfr");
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
            System.out.printf("%s: %.4f bytes a packet over %d packets%n", threadName, perPacket, PACKETS);
            return perPacket;
        } finally {
            Files.deleteIfExists(recorded);
        }
    }

    private static long allocatedBy(final @NotNull String threadName, final @NotNull Path recorded)
            throws Exception {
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
    // insists on seeing cannot be scalar-replaced out of the reading, and counts on both routes -
    // the offloaded half runs on the pool's thread, so the count is written from there and read
    // after the pool has been shut down and joined.
    static final class Holder implements MessageListener {

        volatile long received;

        @Override
        public void onMessage(final Message packet) {
            delivered = packet;
            this.received++;
        }
    }
}
