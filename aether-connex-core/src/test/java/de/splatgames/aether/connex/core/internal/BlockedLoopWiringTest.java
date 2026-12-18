package de.splatgames.aether.connex.core.internal;

import com.example.slow.BlockingWork;
import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.core.internal.logging.RecordedLogs;
import io.netty.bootstrap.Bootstrap;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.local.LocalAddress;
import io.netty.channel.local.LocalChannel;
import io.netty.channel.local.LocalIoHandler;
import io.netty.channel.local.LocalServerChannel;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.event.Level;

import java.lang.reflect.Field;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

// The wiring, end to end, over Netty's in-memory transport: a real event loop the test thread is not,
// a connection installed through the facade, and an application listener that stops answering on it.
// The server and the client sit on groups of their own, one thread each, so that a listener holding
// the accepted channel's loop cannot also hold the thread the test writes from.
class BlockedLoopWiringTest {

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final int HELLO_ID = 0x00;

    private static final int MAX_FRAME_LENGTH = 1024;

    private static final int LARGEST_NAME = 64;

    private static final long WAIT_MILLIS = 120_000L;

    private static final int WAIT_SECONDS = 120;

    // More than the one cycle the growth needs to show, so that a reading of one below is the answer
    // to "how many does a cycle leave" rather than a coincidence of having run it twice.
    private static final int INSTALL_CYCLES = 20;

    private EventLoopGroup serverLoops;

    private EventLoopGroup clientLoops;

    @BeforeEach
    void startEventLoops() {
        this.serverLoops = new MultiThreadIoEventLoopGroup(1, LocalIoHandler.newFactory());
        this.clientLoops = new MultiThreadIoEventLoopGroup(1, LocalIoHandler.newFactory());
    }

    @AfterEach
    void stopEventLoops() throws InterruptedException {
        this.clientLoops.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS).await(WAIT_SECONDS, TimeUnit.SECONDS);
        this.serverLoops.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS).await(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    @Test
    void installingAConnectionStartsAWatchOnItsLoopAndUninstallingGivesItBack() throws Exception {
        final ConnexChannel connex =
                ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
        try (RecordedLogs listening = RecordedLogs.capturing(BlockedLoopDetector.class, Level.TRACE)) {
            awaitNoLoopsWatched();
            final Accepted accepted = accept(connex, packet -> { });
            try {
                assertThat(BlockedLoopDetector.forThisJvm().watchedLoopCount())
                        .as("a connection whose loop nobody watches is a connection whose handler can "
                                + "stop answering without anything noticing")
                        .isOne();

                onTheAcceptedLoop(accepted, () -> connex.uninstall(accepted.channel()));

                assertThat(BlockedLoopDetector.forThisJvm().watchedLoopCount())
                        .as("the framework stepped out of that channel, so the loop it was running on "
                                + "is nobody's business afterwards")
                        .isZero();
            } finally {
                accepted.close();
            }
            assertThat(listening.written()).isZero();
        }
    }

    @Test
    void aConnectionThatClosesWithoutBeingUninstalledStillGivesItsWatchBack() throws Exception {
        final ConnexChannel connex =
                ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
        try (RecordedLogs listening = RecordedLogs.capturing(BlockedLoopDetector.class, Level.TRACE)) {
            awaitNoLoopsWatched();
            final Accepted accepted = accept(connex, packet -> { });
            assertThat(BlockedLoopDetector.forThisJvm().watchedLoopCount()).isOne();

            accepted.close();
            awaitNoLoopsWatched();

            assertThat(BlockedLoopDetector.forThisJvm().watchedLoopCount())
                    .as("most connections end by closing rather than by being handed back, and a "
                            + "watch that only an uninstall released would outlive every one of them")
                    .isZero();
            assertThat(listening.written()).isZero();
        }
    }

    @Test
    void installingAndUninstallingOneOpenChannelLeavesItWithOneCloseListenerRatherThanOnePerInstall()
            throws Exception {
        final ConnexChannel connex =
                ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
        try (RecordedLogs listening = RecordedLogs.capturing(BlockedLoopDetector.class, Level.TRACE)) {
            awaitNoLoopsWatched();
            final Accepted accepted = accept(connex, packet -> { });
            try {
                for (int cycle = 0; cycle < INSTALL_CYCLES; cycle++) {
                    onTheAcceptedLoop(accepted, () -> {
                        connex.uninstall(accepted.channel());
                        connex.install(accepted.channel(), (phase, connection) -> (HelloListener) packet -> { });
                    });
                }

                assertThat(closeListenersOn(accepted.channel()))
                        .as("an install and an uninstall on a channel that stays open are a documented "
                                + "pair, and each cycle adding a registration the uninstall never "
                                + "removes grows the channel's own close promise for as long as it "
                                + "lives - through ordinary use of the two methods rather than "
                                + "through any misuse of them")
                        .isOne();
                assertThat(BlockedLoopDetector.forThisJvm().watchedLoopCount())
                        .as("and the loop is watched once at the end of it, not once per cycle")
                        .isOne();

                onTheAcceptedLoop(accepted, () -> connex.uninstall(accepted.channel()));
                assertThat(closeListenersOn(accepted.channel()))
                        .as("the last uninstall takes the last one off too, because a channel handed "
                                + "back to the application carries nothing of this framework's")
                        .isZero();
            } finally {
                accepted.close();
            }
            assertThat(listening.written()).isZero();
        }
    }

    @Test
    void aPacketListenerThatBlocksTheEventLoopIsReportedWithTheFrameItBlockedIn() throws Exception {
        final CountDownLatch released = new CountDownLatch(1);
        final ConnexChannel connex =
                ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
        final List<String> lines;
        try (RecordedLogs logs = RecordedLogs.capturing(BlockedLoopDetector.class, Level.TRACE)) {
            awaitNoLoopsWatched();
            final Accepted accepted = accept(connex, packet -> BlockingWork.holdTheEventLoopUntil(released));
            try {
                accepted.client().writeAndFlush(framedHello("ada")).sync();
                lines = awaitOneLine(logs);
            } finally {
                released.countDown();
                accepted.close();
            }
        }

        assertThat(lines).hasSize(1);
        assertThat(lines.getFirst())
                .as("a listener that stops answering stalls every connection on that loop, and the "
                        + "report names the listener's own frame rather than the dispatch that called "
                        + "it or the transport underneath")
                .contains("It is blocked in com.example.slow.BlockingWork.holdTheEventLoopUntil(BlockingWork.java:");
    }

    private @NotNull Accepted accept(final @NotNull ConnexChannel connex,
                                     final @NotNull HelloListener listener) throws Exception {
        final LocalAddress address = new LocalAddress("connex-blocked-loop-" + System.nanoTime());
        final AtomicReference<Channel> child = new AtomicReference<>();
        final CountDownLatch installed = new CountDownLatch(1);
        final Channel server = new ServerBootstrap()
                .group(this.serverLoops, this.serverLoops)
                .channel(LocalServerChannel.class)
                .childHandler(new ChannelInitializer<LocalChannel>() {
                    @Override
                    protected void initChannel(final LocalChannel accepted) {
                        connex.install(accepted, (phase, connection) -> listener);
                        child.set(accepted);
                        installed.countDown();
                    }
                })
                .bind(address)
                .sync()
                .channel();

        // Deliberately not this framework's: it writes the frame by hand, so nothing about the
        // reading end depends on a second installation whose own watch would be counted too.
        final Channel client = new Bootstrap()
                .group(this.clientLoops)
                .channel(LocalChannel.class)
                .handler(new ChannelInboundHandlerAdapter())
                .connect(address)
                .sync()
                .channel();
        assertThat(installed.await(WAIT_SECONDS, TimeUnit.SECONDS))
                .as("the accepted channel has to have been installed into before the test runs")
                .isTrue();
        return new Accepted(server, client, child.get());
    }

    // Netty's promise counts its own listeners and publishes nothing about how many it holds, and the
    // growth this asserts against has no other symptom until the heap is read: what an install leaves
    // behind on a channel that stays open is invisible to every public call on that channel.
    private static int closeListenersOn(final @NotNull Channel channel) throws Exception {
        final Object promise = channel.closeFuture();
        final Object many = fieldOf(promise, "listeners");
        if (many != null) {
            final Field size = many.getClass().getDeclaredField("size");
            size.setAccessible(true);
            return size.getInt(many);
        }
        return fieldOf(promise, "listener") == null ? 0 : 1;
    }

    private static @Nullable Object fieldOf(final @NotNull Object promise, final @NotNull String name)
            throws Exception {
        for (Class<?> type = promise.getClass(); type != null; type = type.getSuperclass()) {
            try {
                final Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(promise);
            } catch (final NoSuchFieldException notHere) {
                continue;
            }
        }
        throw new AssertionError("No field named \"" + name + "\" on " + promise.getClass()
                + " or above it, so this test can no longer see what it was written to see.");
    }

    private static void onTheAcceptedLoop(final @NotNull Accepted accepted, final @NotNull Runnable work)
            throws Exception {
        accepted.channel().eventLoop().submit(work).get(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    private static void awaitNoLoopsWatched() throws InterruptedException {
        final long deadline = System.currentTimeMillis() + WAIT_MILLIS;
        while (System.currentTimeMillis() < deadline
                && BlockedLoopDetector.forThisJvm().watchedLoopCount() > 0) {
            Thread.sleep(10L);
        }
    }

    private static @NotNull List<String> awaitOneLine(final @NotNull RecordedLogs logs)
            throws InterruptedException {
        final long deadline = System.currentTimeMillis() + WAIT_MILLIS;
        while (System.currentTimeMillis() < deadline) {
            final List<String> messages = logs.messages();
            if (!messages.isEmpty()) {
                return messages;
            }
            Thread.sleep(10L);
        }
        return logs.messages();
    }

    // Direct rather than heap: this frame is handed to a pipeline that owns it afterwards, and
    // Netty's leak detector never sees an unpooled heap buffer at any detection level.
    private static @NotNull ByteBuf framedHello(final @NotNull String name) {
        final ByteBuf payload = Unpooled.directBuffer();
        final PacketBuffer body = PacketBuffer.wrapping(payload);
        body.writeVarInt(HELLO_ID);
        body.writeString(name);
        final ByteBuf frame = Unpooled.directBuffer();
        PacketBuffer.wrapping(frame).writeVarInt(payload.readableBytes());
        frame.writeBytes(payload);
        payload.release();
        return frame;
    }

    private static @NotNull Protocol protocol() {
        return new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, HELLO_ID,
                        Hello.class, HelloListener.class, new HelloCodec())
                .build();
    }

    private record Accepted(Channel server, Channel client, Channel channel) {

        private void close() throws InterruptedException {
            this.client.close().await(WAIT_SECONDS, TimeUnit.SECONDS);
            this.server.close().await(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    interface HelloListener extends PacketListener {

        void onHello(Hello packet);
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
}
