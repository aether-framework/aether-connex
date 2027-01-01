package de.splatgames.aether.connex;

import de.splatgames.aether.connex.CumulationCheckTest.Switch;
import de.splatgames.aether.connex.CumulationCheckTest.SwitchCodec;
import de.splatgames.aether.connex.CumulationCheckTest.SwitchListener;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.api.protocol.DispatchMode;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseAttributes;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.protocol.SecurityLevel;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/**
 * {@link ConnexChannel#refusePlaintextPiggyBackedOnAHandover(io.netty.channel.Channel)} called where
 * no listener call binds it to a packet, on an embedded channel and without any encryption stage
 * around it: the method itself refuses.
 *
 * <p>The call belongs to a packet when it is made in the listener of that packet, or by a task that
 * was queued on the event loop while that listener ran. A call made after the listener returned, and
 * a task that already waited on the event loop when the listener was called, belong to no packet.
 */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class HandoverOutsideAListenerCallTest {

    private static final int MAX_FRAME_LENGTH = 1024;

    private static final int SWITCH_ID = 0x00;

    private static final int WAIT_SECONDS = 30;

    @Test
    void aCallAfterTheListenerReturnedIsRefusedInAPhaseOnTheEventLoop() {
        final Protocol protocol = protocol("after-the-listener", DispatchMode.EVENT_LOOP, SecurityLevel.ENCRYPTED);
        final EmbeddedChannel channel = new EmbeddedChannel();
        try {
            ConnexChannel.forProtocol(protocol, PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH)
                    .install(channel, (phase, connection) -> (SwitchListener) packet -> { });
            channel.writeInbound(framed("switch"));

            final Throwable refusal =
                    catchThrowable(() -> ConnexChannel.refusePlaintextPiggyBackedOnAHandover(channel));

            assertRefusedAsBoundToNoPacket(refusal, channel);
        } finally {
            catchThrowable(channel::finishAndReleaseAll);
        }
    }

    @Test
    void aCallAfterTheListenerWasCalledIsRefusedInAnOffloadedPhase() throws Exception {
        // Without a declared transition into an encrypted phase, so that the connection never
        // pauses: the offload thread then queues nothing on the embedded channel's event loop.
        final Protocol protocol =
                protocol("after-an-offloaded-listener", DispatchMode.ORDERED_OFFLOAD, SecurityLevel.PLAINTEXT);
        final ConnexChannel connex =
                ConnexChannel.forProtocol(protocol, PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
        final EmbeddedChannel channel = new EmbeddedChannel();
        final CountDownLatch called = new CountDownLatch(1);
        try {
            connex.install(channel, (phase, connection) -> (SwitchListener) packet -> called.countDown());
            channel.writeInbound(framed("switch"));
            assertThat(called.await(WAIT_SECONDS, TimeUnit.SECONDS)).as("the listener was called").isTrue();

            final Throwable refusal =
                    catchThrowable(() -> ConnexChannel.refusePlaintextPiggyBackedOnAHandover(channel));

            assertRefusedAsBoundToNoPacket(refusal, channel);
        } finally {
            catchThrowable(channel::finishAndReleaseAll);
            connex.shutdownOffloadedDelivery().await(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    @Test
    void aTaskThatWaitedOnTheEventLoopBeforeTheListenerWasCalledIsRefused() {
        final Protocol protocol = protocol("waited-before", DispatchMode.EVENT_LOOP, SecurityLevel.ENCRYPTED);
        final EmbeddedChannel channel = new EmbeddedChannel();
        final AtomicReference<Throwable> refusal = new AtomicReference<>();
        try {
            // The listener queues a task of its own, so the connection pauses behind its packet.
            ConnexChannel.forProtocol(protocol, PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH)
                    .install(channel, (phase, connection) ->
                            (SwitchListener) packet -> channel.eventLoop().execute(() -> { }));
            channel.eventLoop().execute(() -> refusal.set(
                    catchThrowable(() -> ConnexChannel.refusePlaintextPiggyBackedOnAHandover(channel))));

            // fireChannelRead, which runs none of the waiting tasks itself.
            channel.pipeline().fireChannelRead(framed("switch"));
            channel.runPendingTasks();

            assertRefusedAsBoundToNoPacket(refusal.get(), channel);
        } finally {
            catchThrowable(channel::finishAndReleaseAll);
        }
    }

    @Test
    void aTaskTheListenerQueuedIsAcceptedAlsoWhenOtherTasksWaitedBeforeIt() {
        final Protocol protocol =
                protocol("queued-by-the-listener", DispatchMode.EVENT_LOOP, SecurityLevel.ENCRYPTED);
        final EmbeddedChannel channel = new EmbeddedChannel();
        final AtomicReference<Throwable> refusal = new AtomicReference<>();
        final AtomicReference<Boolean> ran = new AtomicReference<>(false);
        try {
            ConnexChannel.forProtocol(protocol, PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH)
                    .install(channel, (phase, connection) -> (SwitchListener) packet ->
                            channel.eventLoop().execute(() -> {
                                refusal.set(catchThrowable(
                                        () -> ConnexChannel.refusePlaintextPiggyBackedOnAHandover(channel)));
                                ran.set(true);
                            }));
            channel.eventLoop().execute(() -> { });

            channel.pipeline().fireChannelRead(framed("switch"));
            channel.runPendingTasks();

            assertThat(ran.get()).as("the task of the listener ran").isTrue();
            assertThat(refusal.get()).as("the call of the task the listener queued").isNull();
            assertThat(channel.isOpen()).isTrue();
        } finally {
            catchThrowable(channel::finishAndReleaseAll);
        }
    }

    private static void assertRefusedAsBoundToNoPacket(final Throwable refusal,
                                                       final @NotNull EmbeddedChannel channel) {
        assertThat(refusal).isInstanceOf(ProtocolViolationException.class)
                .hasMessageContaining("AC3006")
                .hasMessageContaining("outside the listener of a packet");
        assertThat(channel.isOpen()).as("the connection is closed").isFalse();
    }

    // One plaintext phase that leads into a phase of the given level.
    private static @NotNull Protocol protocol(final @NotNull String name, final @NotNull DispatchMode mode,
                                              final @NotNull SecurityLevel next) {
        final PhaseId login = PhaseId.of(name + "-login");
        final PhaseId play = PhaseId.of(name + "-play");
        return new PacketRegistry()
                .declarePhase(login, PhaseAttributes.defaults().withDispatchMode(mode))
                .declarePhase(play, PhaseAttributes.defaults().withSecurityLevel(next))
                .declareInitialPhase(login)
                .declareTransition(login, play)
                .register(login, PacketDirection.TO_ACCEPTOR, SWITCH_ID,
                        Switch.class, SwitchListener.class, new SwitchCodec())
                .build();
    }

    private static @NotNull ByteBuf framed(final @NotNull String name) {
        final ByteBuf payload = Unpooled.buffer();
        final ByteBuf frame = Unpooled.buffer();
        try {
            final PacketBuffer body = PacketBuffer.wrapping(payload);
            body.writeVarInt(SWITCH_ID);
            body.writeString(name);
            PacketBuffer.wrapping(frame).writeVarInt(payload.readableBytes());
            frame.writeBytes(payload);
            return frame.retain();
        } finally {
            payload.release();
            frame.release();
        }
    }
}
