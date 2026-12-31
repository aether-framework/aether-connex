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
import io.netty.bootstrap.Bootstrap;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.ByteBuf;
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
import io.netty.util.ReferenceCountUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/**
 * A handover on a connection paused behind a packet of a phase declared
 * {@link DispatchMode#ORDERED_OFFLOAD}, made while that packet still waits for the offload thread,
 * and made by its listener once the thread has entered it. On the local transport, with one offload
 * thread that a packet of another connection holds, so the order is fixed by latches.
 *
 * <p>The documentation of
 * {@link ConnexChannel#refusePlaintextPiggyBackedOnAHandover(io.netty.channel.Channel)}: "A task that
 * already waited on the event loop when the listener was called, or when the listener of an
 * offloaded phase was entered, is outside it too", and a call outside the window of a packet is
 * refused with {@code AC3006}. A call that the listener queues with {@code execute} before it
 * returns belongs to its packet and goes ahead.
 */
@Timeout(value = 120, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class HandoverBeforeAnOffloadedListenerWasEnteredTest {

    private static final PhaseId LOGIN = PhaseId.of("not-entered-login");

    private static final PhaseId PLAY = PhaseId.of("not-entered-play");

    private static final int SWITCH_ID = 0x00;

    private static final int MAX_FRAME_LENGTH = 1024;

    private static final int WAIT_SECONDS = 30;

    private static final String HOLD = "hold";

    private static final String SWITCH = "switch";

    private static final AtomicInteger LOCAL_ADDRESSES = new AtomicInteger();

    private final CountDownLatch theThreadIsHeld = new CountDownLatch(1);

    private final CountDownLatch letTheThreadGo = new CountDownLatch(1);

    private final CountDownLatch theListenerWasEntered = new CountDownLatch(1);

    private final CountDownLatch theListenersHandoverRan = new CountDownLatch(1);

    private final CompletableFuture<Throwable> theListenersHandover = new CompletableFuture<>();

    private final List<String> failures = new CopyOnWriteArrayList<>();

    private EventLoopGroup loops;

    private ConnexChannel connex;

    private Channel listening;

    @BeforeEach
    void startTheLoopsAndTheAcceptor() throws Exception {
        this.loops = new MultiThreadIoEventLoopGroup(2, LocalIoHandler.newFactory());
        // One offload thread, so that a packet of one connection waits behind the listener of another.
        this.connex = ConnexChannel.forOneConnection(protocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
    }

    @AfterEach
    void stopEverything() throws Exception {
        this.letTheThreadGo.countDown();
        if (this.listening != null) {
            this.listening.close().sync();
        }
        if (this.connex != null) {
            this.connex.shutdownOffloadedDelivery().await(WAIT_SECONDS, TimeUnit.SECONDS);
        }
        this.loops.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS).await(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    @Test
    void aHandoverWhileThePausedPacketWaitsForTheOffloadThreadIsRefused() throws Exception {
        final Channel switching = connectAPeerThatSwitchesWhileTheThreadIsHeld(false);

        final Throwable refusal = switching.eventLoop()
                .submit(() -> catchThrowable(
                        () -> ConnexChannel.refusePlaintextPiggyBackedOnAHandover(switching)))
                .get(WAIT_SECONDS, TimeUnit.SECONDS);

        assertThat(this.theListenerWasEntered.getCount()).as("the listener of the switch packet was entered")
                .isEqualTo(1L);
        assertThat(refusal).isInstanceOf(ProtocolViolationException.class).hasMessageContaining("AC3006");
        assertThat(switching.closeFuture().await(WAIT_SECONDS, TimeUnit.SECONDS)).as("the connection ends")
                .isTrue();
    }

    @Test
    void aHandoverTheListenerQueuesOnceItWasEnteredIsAccepted() throws Exception {
        final Channel switching = connectAPeerThatSwitchesWhileTheThreadIsHeld(true);

        this.letTheThreadGo.countDown();
        await(this.theListenersHandoverRan);

        assertThat(this.theListenersHandover.get(WAIT_SECONDS, TimeUnit.SECONDS))
                .as("the call of the handover the listener queued").isNull();
        assertThat(switching.isOpen()).as("the connection is open").isTrue();
        assertThat(this.failures).as("what the pipeline was told").isEmpty();
    }

    // Holds the one offload thread with the listener of a packet of a first connection, then lets a
    // second connection receive the switch packet and returns that connection's acceptor end once it
    // has paused behind the packet: the packet waits for the thread, its listener is not entered.
    private @NotNull Channel connectAPeerThatSwitchesWhileTheThreadIsHeld(final boolean listenerHandsOver)
            throws Exception {
        final LocalAddress address = new LocalAddress("not-entered-" + LOCAL_ADDRESSES.incrementAndGet());
        final List<CompletableFuture<Channel>> accepted =
                List.of(new CompletableFuture<>(), new CompletableFuture<>());
        final AtomicInteger next = new AtomicInteger();
        final ConnexChannel installing = this.connex;
        final List<String> told = this.failures;
        this.listening = new ServerBootstrap().group(this.loops).channel(LocalServerChannel.class)
                .childHandler(new ChannelInitializer<Channel>() {
                    @Override
                    protected void initChannel(final Channel channel) {
                        installing.install(channel, (phase, connection) ->
                                (SwitchListener) packet -> handle(channel, packet, listenerHandsOver));
                        channel.pipeline().addLast(new Closing(told));
                        accepted.get(next.getAndIncrement()).complete(channel);
                    }
                })
                .bind(address).sync().channel();

        final Channel holdingPeer = connect(address);
        accepted.get(0).get(WAIT_SECONDS, TimeUnit.SECONDS);
        holdingPeer.writeAndFlush(framed(HOLD)).sync();
        await(this.theThreadIsHeld);

        final Channel switchingPeer = connect(address);
        final Channel switching = accepted.get(1).get(WAIT_SECONDS, TimeUnit.SECONDS);
        switchingPeer.writeAndFlush(framed(SWITCH)).sync();
        awaitThePause(switching);
        return switching;
    }

    private void handle(final @NotNull Channel channel, final @NotNull Switch packet,
                        final boolean listenerHandsOver) {
        if (HOLD.equals(packet.name())) {
            this.theThreadIsHeld.countDown();
            await(this.letTheThreadGo);
            return;
        }
        this.theListenerWasEntered.countDown();
        if (listenerHandsOver) {
            channel.eventLoop().execute(() -> {
                this.theListenersHandover.complete(
                        catchThrowable(() -> ConnexChannel.refusePlaintextPiggyBackedOnAHandover(channel)));
                this.theListenersHandoverRan.countDown();
            });
        }
    }

    private @NotNull Channel connect(final @NotNull LocalAddress address) throws InterruptedException {
        return new Bootstrap().group(this.loops).channel(LocalChannel.class)
                .handler(new Closing(new CopyOnWriteArrayList<>())).connect(address).sync().channel();
    }

    // Returns once the acceptor has stopped reading behind the switch packet. Each round waits for
    // the event loop itself, so nothing here is a guess about time.
    private static void awaitThePause(final @NotNull Channel acceptor) throws Exception {
        final long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
        while (acceptor.eventLoop().submit(() -> acceptor.config().isAutoRead())
                .get(WAIT_SECONDS, TimeUnit.SECONDS)) {
            assertThat(System.nanoTime()).as("the acceptor pauses behind the switch packet").isLessThan(until);
        }
    }

    private static void await(final @NotNull CountDownLatch latch) {
        try {
            if (!latch.await(WAIT_SECONDS, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Waited " + WAIT_SECONDS + " seconds in vain.");
            }
        } catch (final InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting.", interrupted);
        }
    }

    private static final class Closing extends ChannelInboundHandlerAdapter {

        private final List<String> failures;

        Closing(final @NotNull List<String> failures) {
            this.failures = failures;
        }

        @Override
        public void channelRead(final ChannelHandlerContext ctx, final Object message) {
            ReferenceCountUtil.release(message);
        }

        @Override
        public void exceptionCaught(final ChannelHandlerContext ctx, final Throwable cause) {
            this.failures.add(String.valueOf(cause.getMessage()));
            ctx.close();
        }
    }

    // An offloaded plaintext phase with a declared transition into an encrypted phase, so that the
    // connection pauses behind each of its packets.
    private static @NotNull Protocol protocol() {
        return new PacketRegistry()
                .declarePhase(LOGIN, PhaseAttributes.defaults().withDispatchMode(DispatchMode.ORDERED_OFFLOAD))
                .declarePhase(PLAY, PhaseAttributes.defaults().withSecurityLevel(SecurityLevel.ENCRYPTED))
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, SWITCH_ID,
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
