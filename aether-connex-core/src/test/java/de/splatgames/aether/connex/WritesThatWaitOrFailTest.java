package de.splatgames.aether.connex;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.connection.ConnectionAttributes;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import io.netty.bootstrap.Bootstrap;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.ChannelOutboundBuffer;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import io.netty.util.ReferenceCountUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * What a connection does with bytes that wait for a peer that does not read, and with a write that
 * fails: the first is bounded by a limit that closes the connection with {@code AC4014}, the second
 * closes the connection wherever it fails.
 */
class WritesThatWaitOrFailTest {

    private static final PhaseId OPEN = PhaseId.of("open");

    private static final int MAX_FRAME_LENGTH = 64 * 1024;

    private static final int BLOB_BYTES = 8 * 1024;

    private static final long LIMIT = 256 * 1024;

    // Far more than the limit and every socket buffer of a loopback connection together, so a send
    // loop that reaches it without the connection closing has kept everything it sent.
    private static final long SEND_BUDGET_BYTES = 64L * 1024 * 1024;

    private static final int SOCKET_BUFFER_BYTES = 4 * 1024;

    private static final int WAIT_SECONDS = 120;

    private EventLoopGroup sockets;

    @BeforeEach
    void startEventLoops() {
        this.sockets = new MultiThreadIoEventLoopGroup(2, NioIoHandler.newFactory());
    }

    @AfterEach
    void stopEventLoops() throws InterruptedException {
        this.sockets.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS).await(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    @RepeatedTest(3)
    void aPeerThatDoesNotReadIsDisconnectedWithAc4014WhenSendsComeFromAnotherThread() throws Exception {
        final Silent peer = silentPeer(LIMIT);
        try {
            final Blob blob = new Blob(new byte[BLOB_BYTES]);
            long sent = 0;
            while (peer.ended().getCount() > 0 && sent < SEND_BUDGET_BYTES) {
                peer.connection().send(blob);
                sent += BLOB_BYTES;
            }

            assertThat(peer.ended().await(WAIT_SECONDS, TimeUnit.SECONDS))
                    .as("a peer that reads nothing does not keep everything sent to it")
                    .isTrue();
            assertThat(peer.announced())
                    .as("the close is announced with its own code")
                    .anySatisfy(failure -> assertThat(failure)
                            .isInstanceOfSatisfying(ProtocolViolationException.class, violation ->
                                    assertThat(violation.code()).isEqualTo(Diagnostics.PENDING_WRITES_ABOVE_LIMIT)));
        } finally {
            peer.close();
        }
    }

    @Test
    void aPeerThatDoesNotReadIsDisconnectedWithAc4014WhenSendsComeFromTheEventLoop() throws Exception {
        final Silent peer = silentPeer(LIMIT);
        try {
            final Blob blob = new Blob(new byte[BLOB_BYTES]);
            final AtomicReference<Throwable> thrown = new AtomicReference<>();
            final CountDownLatch sending = new CountDownLatch(1);
            peer.accepted().eventLoop().execute(() -> {
                try {
                    // A listener that answers on the loop: the kernel cannot drain the socket while
                    // this task runs, and the sends after the close are discarded rather than thrown.
                    for (long sent = 0; sent < SEND_BUDGET_BYTES; sent += BLOB_BYTES) {
                        peer.connection().send(blob);
                    }
                } catch (final Throwable failure) {
                    thrown.set(failure);
                } finally {
                    sending.countDown();
                }
            });

            assertThat(sending.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
            assertThat(thrown.get()).as("a send on a connection closed over its limit is discarded").isNull();
            assertThat(peer.ended().await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
            assertThat(peer.announced())
                    .anySatisfy(failure -> assertThat(failure)
                            .isInstanceOfSatisfying(ProtocolViolationException.class, violation ->
                                    assertThat(violation.code()).isEqualTo(Diagnostics.PENDING_WRITES_ABOVE_LIMIT)));
        } finally {
            peer.close();
        }
    }

    @Test
    void aConnectionWhosePeerFellBehindIsNotWritableAndBecomesWritableAgainOnceThePeerReads() throws Exception {
        final Silent peer = silentPeer(4L * 1024 * 1024);
        try {
            assertThat(peer.connection().isWritable()).as("nothing waits yet").isTrue();
            final Blob blob = new Blob(new byte[BLOB_BYTES]);
            final CountDownLatch filled = new CountDownLatch(1);
            peer.accepted().eventLoop().execute(() -> {
                while (peer.connection().isWritable()) {
                    peer.connection().send(blob);
                }
                filled.countDown();
            });
            assertThat(filled.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();

            assertThat(peer.connection().isWritable())
                    .as("the peer has fallen behind, and the application can see it")
                    .isFalse();
            assertThat(peer.ended().getCount())
                    .as("falling behind is not yet a reason to close")
                    .isOne();

            peer.startReading();

            assertThat(peer.writableAgain().await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
            assertThat(peer.connection().isWritable())
                    .as("once the peer has read what waited, the connection is writable again")
                    .isTrue();
        } finally {
            peer.close();
        }
    }

    @Test
    void isWritableAnswersTrueWithExactlyHalfTheLimitWaitingAndFalseWithOneByteMore() {
        final EmbeddedChannel atHalf = new EmbeddedChannel();
        final EmbeddedChannel pastHalf = new EmbeddedChannel();
        try {
            final Connection half = waitingOn(atHalf, 500);
            final Connection more = waitingOn(pastHalf, 501);

            assertThat(atHalf.isWritable())
                    .as("Netty's own high water mark, 64 KiB, is far away, so only the half counts")
                    .isTrue();
            assertThat(half.isWritable())
                    .as("500 of a limit of 1,000 bytes waiting is not more than half the limit")
                    .isTrue();
            assertThat(pastHalf.isWritable()).isTrue();
            assertThat(more.isWritable())
                    .as("501 of a limit of 1,000 bytes waiting is more than half the limit")
                    .isFalse();
            assertThat(pastHalf.isOpen()).as("not writable is not yet a reason to close").isTrue();
        } finally {
            atHalf.finishAndReleaseAll();
            pastHalf.finishAndReleaseAll();
        }
    }

    @Test
    void aWriteWhosePromiseFailsAtOnceClosesTheConnectionAndIsAnnounced() {
        final EmbeddedChannel channel = new EmbeddedChannel(new FailingWrites());
        final Connection connection = installedInto(channel);
        final Announced announced = announcedOn(channel);

        connection.send(new Blob(new byte[16]));

        assertThat(channel.isOpen()).as("a packet that was not written is not left behind silently").isFalse();
        assertThat(announced.failures()).singleElement().isInstanceOf(IOException.class);
        channel.finishAndReleaseAll();
    }

    @Test
    void aWriteWhosePromiseFailsLaterClosesTheConnectionAndIsAnnounced() {
        final HeldWrites held = new HeldWrites();
        final EmbeddedChannel channel = new EmbeddedChannel(held);
        final Connection connection = installedInto(channel);
        final Announced announced = announcedOn(channel);

        connection.send(new Blob(new byte[16]));
        assertThat(channel.isOpen()).as("the write has not finished either way").isTrue();
        held.promise().setFailure(new IOException("the socket refused the bytes, as this test asked"));
        channel.runPendingTasks();

        assertThat(channel.isOpen()).isFalse();
        assertThat(announced.failures()).singleElement().isInstanceOf(IOException.class);
        channel.finishAndReleaseAll();
    }

    @Test
    void aWriteFailedByACloseSomebodyElseStartedIsPartOfThatCloseAndNotAnnounced() {
        final EmbeddedChannel channel = new EmbeddedChannel(new FailsWhatItHoldsWhenClosed());
        final Connection connection = installedInto(channel);
        final Announced announced = announcedOn(channel);
        connection.send(new Blob(new byte[16]));

        channel.close();
        channel.runPendingTasks();

        assertThat(announced.failures()).as("a write failed by the ending is not news").isEmpty();
        channel.finishAndReleaseAll();
    }

    @Test
    void anErrorWhileAPacketIsEncodedOnTheEventLoopClosesTheConnectionAndLeavesTheCall() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Connection connection = installedInto(channel);

        assertThatThrownBy(() -> connection.send(new Faulty()))
                .isInstanceOf(OutOfMemoryError.class);

        assertThat(channel.isOpen()).isFalse();
        channel.finishAndReleaseAll();
    }

    @Test
    void anErrorWhileAPacketIsEncodedForAnotherThreadClosesTheConnectionAndIsAnnounced() throws Exception {
        final Silent peer = silentPeer(LIMIT);
        try {
            peer.connection().send(new Faulty());

            assertThat(peer.ended().await(WAIT_SECONDS, TimeUnit.SECONDS))
                    .as("the caller has returned, so the failure closes the connection instead")
                    .isTrue();
            assertThat(peer.announced())
                    .anySatisfy(failure -> assertThat(failure).isInstanceOf(OutOfMemoryError.class));
        } finally {
            peer.close();
        }
    }

    @Test
    void aPacketTooLongForOneFrameOnTheEventLoopIsThrownAtTheCallerWhoDecidesWhatFollows() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Connection connection = ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, 64, 64)
                .install(channel, (phase, established) -> new Quiet());

        assertThatThrownBy(() -> connection.send(new Blob(new byte[100])))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("more than one frame can carry");

        assertThat(channel.isOpen())
                .as("nothing reached the wire, and the caller that was handed the exception decides")
                .isTrue();
        channel.finishAndReleaseAll();
    }

    @Test
    void theDefaultLimitIsFourMebibytesAndAtLeastTheLargestFrame() {
        assertThat(ConnexChannel.DEFAULT_MAX_PENDING_WRITE_BYTES).isEqualTo(4L * 1024 * 1024);
        assertThat(ConnexChannel.DEFAULT_MAX_PENDING_WRITE_BYTES).isGreaterThanOrEqualTo(2_097_151L);
    }

    @Test
    void aLimitSmallerThanTheFrameLimitIsRefusedBeforeAnythingIsBuilt() {
        assertThatThrownBy(() -> ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR,
                MAX_FRAME_LENGTH, MAX_FRAME_LENGTH - 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(String.valueOf(MAX_FRAME_LENGTH - 1));
        assertThatThrownBy(() -> Connex.server(protocol(), new InetSocketAddress("127.0.0.1", 0),
                MAX_FRAME_LENGTH, 0, (phase, connection) -> new Quiet()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH,
                MAX_FRAME_LENGTH)).as("a limit of exactly one frame is accepted").isNotNull();
    }

    @Test
    void aConnectionWrittenAgainst010AnswersWritableByDefault() {
        final Connection minimal = new MinimalConnection();

        assertThat(minimal.isWritable()).isTrue();
    }

    private static Connection installedInto(final @NotNull EmbeddedChannel channel) {
        return ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH)
                .install(channel, (phase, established) -> new Quiet());
    }

    // Installs with a limit of 1,000 bytes and leaves exactly the given number of bytes, as Netty
    // counts them, waiting in the channel's outbound buffer: written and not flushed, as bytes wait
    // that the socket has not taken yet. Netty adds a fixed overhead to each message, so an empty
    // message measures it first, and a second message brings the sum to the given number.
    private static Connection waitingOn(final @NotNull EmbeddedChannel channel, final long bytes) {
        final Connection connection = ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, 64, 1_000)
                .install(channel, (phase, established) -> new Quiet());
        final ChannelOutboundBuffer waiting = channel.unsafe().outboundBuffer();
        assertThat(waiting.totalPendingWriteBytes()).as("nothing waits after the install").isZero();
        channel.pipeline().firstContext().write(Unpooled.EMPTY_BUFFER);
        final long overhead = waiting.totalPendingWriteBytes();
        channel.pipeline().firstContext().write(Unpooled.buffer().writeZero((int) (bytes - 2 * overhead)));
        assertThat(waiting.totalPendingWriteBytes()).as("bytes waiting").isEqualTo(bytes);
        return connection;
    }

    private static Announced announcedOn(final @NotNull Channel channel) {
        final Announced announced = new Announced();
        channel.pipeline().addLast(announced);
        return announced;
    }

    private Silent silentPeer(final long limit) throws InterruptedException {
        final ConnexChannel connex =
                ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH, limit);
        final AtomicReference<Connection> connection = new AtomicReference<>();
        final AtomicReference<Channel> accepted = new AtomicReference<>();
        final Announced announced = new Announced();
        final WritableAgain writableAgain = new WritableAgain();
        final CountDownLatch ended = new CountDownLatch(1);
        final CountDownLatch installed = new CountDownLatch(1);
        final Channel server = new ServerBootstrap()
                .group(this.sockets)
                .channel(NioServerSocketChannel.class)
                .childOption(ChannelOption.SO_SNDBUF, SOCKET_BUFFER_BYTES)
                .childHandler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(final SocketChannel channel) {
                        final Connection established = connex.install(channel, (phase, c) -> new Quiet());
                        established.onClose(closed -> ended.countDown());
                        channel.pipeline().addLast(announced, writableAgain);
                        accepted.set(channel);
                        connection.set(established);
                        installed.countDown();
                    }
                })
                .bind(new InetSocketAddress("127.0.0.1", 0))
                .sync()
                .channel();
        // A plain socket that never asks for a byte until the test tells it to.
        final Channel client = new Bootstrap()
                .group(this.sockets)
                .channel(NioSocketChannel.class)
                .option(ChannelOption.AUTO_READ, false)
                .option(ChannelOption.SO_RCVBUF, SOCKET_BUFFER_BYTES)
                .handler(new Discarding())
                .connect(server.localAddress())
                .sync()
                .channel();
        assertThat(installed.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
        return new Silent(server, client, accepted.get(), connection.get(), ended, announced, writableAgain);
    }

    private static Protocol protocol() {
        return new PacketRegistry()
                .declarePhase(OPEN)
                .declareInitialPhase(OPEN)
                .register(OPEN, PacketDirection.TO_ACCEPTOR, 0, Ask.class, AskListener.class, new AskCodec())
                .register(OPEN, PacketDirection.TO_INITIATOR, 0, Blob.class, BlobListener.class, new BlobCodec())
                .register(OPEN, PacketDirection.TO_INITIATOR, 1, Faulty.class, BlobListener.class, new FaultyCodec())
                .build();
    }

    private record Silent(Channel server,
                          Channel client,
                          Channel accepted,
                          Connection connection,
                          CountDownLatch ended,
                          Announced announcedHandler,
                          WritableAgain writableAgainHandler) {

        private List<Throwable> announced() {
            return this.announcedHandler.failures();
        }

        private CountDownLatch writableAgain() {
            return this.writableAgainHandler.latch();
        }

        private void startReading() {
            this.client.config().setAutoRead(true);
        }

        private void close() throws InterruptedException {
            this.client.close().sync();
            this.server.close().sync();
            this.accepted.close().sync();
        }
    }

    interface AskListener extends PacketListener {

        void onAsk(Ask packet);
    }

    interface BlobListener extends PacketListener {

        void onBlob(Blob packet);
    }

    record Ask() implements Packet<AskListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
        }

        @Override
        public void handle(final @NotNull AskListener listener) {
            listener.onAsk(this);
        }
    }

    record Blob(byte[] bytes) implements Packet<BlobListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            buffer.writeByteArray(this.bytes);
        }

        @Override
        public void handle(final @NotNull BlobListener listener) {
            listener.onBlob(this);
        }
    }

    // A packet whose encoding runs out of memory, the way an encode does once the process has none
    // left to give.
    record Faulty() implements Packet<BlobListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            throw new OutOfMemoryError("no memory left for this packet, as this test asked");
        }

        @Override
        public void handle(final @NotNull BlobListener listener) {
        }
    }

    record AskCodec() implements Codec<Ask> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Ask value) {
            value.write(buffer);
        }

        @Override
        public @NotNull Ask decode(final @NotNull PacketBuffer buffer) {
            return new Ask();
        }
    }

    record BlobCodec() implements Codec<Blob> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Blob value) {
            value.write(buffer);
        }

        @Override
        public @NotNull Blob decode(final @NotNull PacketBuffer buffer) {
            return new Blob(buffer.readByteArray(MAX_FRAME_LENGTH));
        }
    }

    record FaultyCodec() implements Codec<Faulty> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Faulty value) {
            value.write(buffer);
        }

        @Override
        public @NotNull Faulty decode(final @NotNull PacketBuffer buffer) {
            return new Faulty();
        }
    }

    private static final class Quiet implements AskListener {

        @Override
        public void onAsk(final Ask packet) {
        }
    }

    // Everything that reaches the end of the pipeline as a failure, in order.
    private static final class Announced extends ChannelInboundHandlerAdapter {

        private final List<Throwable> failures = new CopyOnWriteArrayList<>();

        private List<Throwable> failures() {
            return this.failures;
        }

        @Override
        public void exceptionCaught(final ChannelHandlerContext ctx, final Throwable cause) {
            this.failures.add(cause);
        }
    }

    private static final class WritableAgain extends ChannelInboundHandlerAdapter {

        private final CountDownLatch latch = new CountDownLatch(1);

        private CountDownLatch latch() {
            return this.latch;
        }

        @Override
        public void channelWritabilityChanged(final ChannelHandlerContext ctx) {
            if (ctx.channel().isWritable()) {
                this.latch.countDown();
            }
            ctx.fireChannelWritabilityChanged();
        }
    }

    private static final class Discarding extends ChannelInboundHandlerAdapter {

        @Override
        public void channelRead(final ChannelHandlerContext ctx, final Object message) {
            ReferenceCountUtil.release(message);
        }
    }

    // Fails every write at once, as a handler nearer the socket does when it cannot take the bytes.
    private static final class FailingWrites extends ChannelOutboundHandlerAdapter {

        @Override
        public void write(final ChannelHandlerContext ctx, final Object message, final ChannelPromise promise) {
            ReferenceCountUtil.release(message);
            promise.setFailure(new IOException("the socket refused the bytes, as this test asked"));
        }
    }

    // Holds the promise of the first write so the test can decide later how it ends.
    private static final class HeldWrites extends ChannelOutboundHandlerAdapter {

        private final AtomicReference<ChannelPromise> held = new AtomicReference<>();

        private ChannelPromise promise() {
            return this.held.get();
        }

        @Override
        public void write(final ChannelHandlerContext ctx, final Object message, final ChannelPromise promise) {
            ReferenceCountUtil.release(message);
            this.held.compareAndSet(null, promise);
        }
    }

    // Holds every write and fails it while the channel is being closed, before the close reaches the
    // socket, as Netty's SSL handler does with the writes it holds before its handshake has finished.
    private static final class FailsWhatItHoldsWhenClosed extends ChannelOutboundHandlerAdapter {

        private final List<ChannelPromise> held = new CopyOnWriteArrayList<>();

        @Override
        public void write(final ChannelHandlerContext ctx, final Object message, final ChannelPromise promise) {
            ReferenceCountUtil.release(message);
            this.held.add(promise);
        }

        @Override
        public void close(final ChannelHandlerContext ctx, final ChannelPromise promise) {
            for (final ChannelPromise write : this.held) {
                write.setFailure(new IOException("the channel is closing, as this test asked"));
            }
            ctx.close(promise);
        }
    }

    // The smallest Connection a 0.1.0 application could have written: none of the methods added since.
    private static final class MinimalConnection implements Connection {

        private final AtomicBoolean closed = new AtomicBoolean();

        @Override
        public void send(final @NotNull Packet<?> packet) {
        }

        @Override
        public @NotNull PhaseId phase() {
            return OPEN;
        }

        @Override
        public void enterPhase(final @NotNull PhaseId phase) {
        }

        @Override
        public @NotNull ConnectionAttributes attributes() {
            return new ConnectionAttributes();
        }

        @Override
        public @NotNull SocketAddress remoteAddress() {
            return new InetSocketAddress(0);
        }

        @Override
        public void close() {
            this.closed.set(true);
        }

        @Override
        public void onClose(final @NotNull CloseListener listener) {
        }
    }
}
