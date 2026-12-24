package de.splatgames.aether.connex.examples.docs.threads;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.connection.ListenerFactory;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.DispatchMode;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.examples.docs.station.Collector;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.ReadingListener;
import de.splatgames.aether.connex.examples.docs.station.Station;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class BacklogTest {

    private static final InetSocketAddress ANY_PORT =
            new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);

    @Test
    void thePacedReporterNeverHasMoreThanSixteenReadingsUnanswered() throws Exception {
        final AtomicInteger stored = new AtomicInteger();
        final CountDownLatch all = new CountDownLatch(1000);
        final CompletableFuture<LoginAccepted> ready = new CompletableFuture<>();
        final CompletableFuture<PacedReporter> reporter = new CompletableFuture<>();
        final Protocol protocol = StationProtocol.create();
        try (Connex.Server server = Connex.server(protocol, ANY_PORT, StationProtocol.MAX_FRAME_LENGTH,
                (phase, connection) -> new Collector(connection, login -> true,
                        reading -> stored.incrementAndGet()))) {
            final Connection connection = Connex.client(protocol, server.localAddress(),
                    StationProtocol.MAX_FRAME_LENGTH, (phase, established) -> new Station(established, ready,
                            answer -> {
                                reporter.join().stored(answer);
                                all.countDown();
                            }));
            reporter.complete(new PacedReporter(connection));
            connection.send(new Login("north-pier", "secret"));
            ready.get(5, TimeUnit.SECONDS);
            for (int number = 1; number <= 1000; number++) {
                reporter.join().report(new Reading(number, 0));
                assertThat(number - stored.get()).isLessThanOrEqualTo(16);
            }
            assertThat(all.await(5, TimeUnit.SECONDS)).isTrue();
            connection.close();
        }
    }

    @Test
    void theReporterGivesUpWhenNoAnswerComes() throws Exception {
        final CompletableFuture<LoginAccepted> ready = new CompletableFuture<>();
        final CompletableFuture<Connection> closed = new CompletableFuture<>();
        final Protocol protocol = StationProtocol.create();
        try (Connex.Server server = Connex.server(protocol, ANY_PORT, StationProtocol.MAX_FRAME_LENGTH,
                (phase, connection) -> phase.equals(StationProtocol.LOGIN)
                        ? new Collector(connection, login -> true, reading -> { })
                        : (ReadingListener) reading -> { })) {
            final Connection connection = Connex.client(protocol, server.localAddress(),
                    StationProtocol.MAX_FRAME_LENGTH,
                    (phase, established) -> new Station(established, ready, answer -> { }));
            connection.onClose(closed::complete);
            connection.send(new Login("north-pier", "secret"));
            ready.get(5, TimeUnit.SECONDS);
            final PacedReporter reporter = new PacedReporter(connection);
            for (int number = 1; number <= 16; number++) {
                reporter.report(new Reading(number, 0));
            }
            assertThatThrownBy(() -> reporter.report(new Reading(17, 0)))
                    .hasMessage("No reading was stored for 5 seconds.");
            assertThat(closed.get(5, TimeUnit.SECONDS)).isSameAs(connection);

            // On a connection that has ended, report still returns until its places are taken.
            final PacedReporter late = new PacedReporter(connection);
            for (int number = 1; number <= 16; number++) {
                late.report(new Reading(number, 0));
            }
            assertThatThrownBy(() -> late.report(new Reading(17, 0))).isInstanceOf(IOException.class);
        }
    }

    @Test
    void aConnectionWithTooManyWaitingPacketsIsClosed() throws Exception {
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final CompletableFuture<Throwable> failure = new CompletableFuture<>();
        final StationDatabase stuck = new StationDatabase() {
            @Override
            public boolean knows(final Login login) {
                return true;
            }

            @Override
            public void insert(final String station, final Reading reading) {
                entered.countDown();
                try {
                    release.await(20, TimeUnit.SECONDS);
                } catch (final InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        final Protocol protocol = OffloadedProtocol.create(DispatchMode.ORDERED_OFFLOAD);
        final ConnexChannel connex = ConnexChannel.forProtocol(protocol, PacketDirection.TO_ACCEPTOR,
                StationProtocol.MAX_FRAME_LENGTH);
        final MultiThreadIoEventLoopGroup group = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
        try {
            final Channel listening = listen(group, new ChannelInitializer<>() {
                @Override
                protected void initChannel(final Channel channel) {
                    connex.install(channel, (phase, connection) -> new DatabaseCollector(connection, stuck));
                    channel.pipeline().addLast(new ChannelInboundHandlerAdapter() {
                        @Override
                        public void exceptionCaught(final ChannelHandlerContext context, final Throwable cause) {
                            failure.complete(cause);
                        }
                    });
                }
            });
            final CompletableFuture<Connection> closed = new CompletableFuture<>();
            final Connection station = OffloadedStation.logIn(
                    (InetSocketAddress) listening.localAddress(), answer -> { });
            station.onClose(closed::complete);
            station.send(new Reading(1, 0));
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            for (int number = 2; number <= 8192; number++) {
                station.send(new Reading(number, 0));
            }
            assertThat(failure).isNotDone();
            for (int number = 8193; number <= 8194; number++) {
                station.send(new Reading(number, 0));
            }
            assertThat(failure.get(5, TimeUnit.SECONDS)).isInstanceOfSatisfying(ProtocolViolationException.class,
                    violation -> assertThat(violation.code()).isEqualTo(Diagnostics.OFFLOAD_BACKLOG_TOO_LONG));
            assertThat(closed.get(5, TimeUnit.SECONDS)).isSameAs(station);
        } finally {
            release.countDown();
            group.shutdownGracefully(0, 5, TimeUnit.SECONDS).sync();
            assertThat(connex.shutdownOffloadedDelivery().await(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void theGuardClosesAConnectionWhosePeerDoesNotCatchUp() throws Exception {
        final CompletableFuture<Channel> accepted = new CompletableFuture<>();
        final CompletableFuture<Connection> closed = new CompletableFuture<>();
        final CountDownLatch ended = new CountDownLatch(1);
        final CompletableFuture<Connection> sender = new CompletableFuture<>();
        final ConnexChannel connex = ConnexChannel.forProtocol(StationProtocol.create(),
                PacketDirection.TO_ACCEPTOR, StationProtocol.MAX_FRAME_LENGTH);
        final ListenerFactory listeners =
                (phase, connection) -> new Collector(connection, login -> true, reading -> { });
        final long limitMillis = 500;
        final MultiThreadIoEventLoopGroup group = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
        try {
            final Channel listening = listen(group, new ChannelInitializer<>() {
                @Override
                protected void initChannel(final Channel channel) {
                    // @start region="when-packets-arrive-too-fast-install"
                    Connection connection = connex.install(channel, listeners);
                    channel.pipeline().addLast(
                            new SlowReaderGuard(limitMillis));
                    // @end
                    connection.onClose(closed::complete);
                    connection.onClose(gone -> ended.countDown());
                    sender.complete(connection);
                    accepted.complete(channel);
                }
            });
            final InetSocketAddress address = (InetSocketAddress) listening.localAddress();
            try (Socket idle = new Socket()) {
                // Small buffers at both ends: the systems would otherwise take megabytes before a peer counts as slow.
                idle.setReceiveBufferSize(4096);
                idle.connect(address, 5000);
                final Channel channel = accepted.get(5, TimeUnit.SECONDS);
                final Connection connection = sender.get(5, TimeUnit.SECONDS);
                final long limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
                while (!closed.isDone() && System.nanoTime() < limit) {
                    // The network can take more than it first did, so the sender goes on until the guard steps in.
                    channel.eventLoop().submit(() -> {
                        for (int packet = 0; packet < 1000 && channel.isWritable(); packet++) {
                            connection.send(new LoginAccepted(60));
                        }
                    }).sync();
                    ended.await(channel.isWritable() ? 0 : 10, TimeUnit.MILLISECONDS);
                }
                assertThat(closed.get(5, TimeUnit.SECONDS)).isSameAs(connection);
                assertThat(idle.isConnected()).isTrue();
            }
        } finally {
            group.shutdownGracefully(0, 5, TimeUnit.SECONDS).sync();
        }
    }

    private static Channel listen(final MultiThreadIoEventLoopGroup group, final ChannelInitializer<Channel> children)
            throws InterruptedException {
        return new ServerBootstrap().group(group).channel(NioServerSocketChannel.class)
                .childOption(ChannelOption.SO_SNDBUF, 8192).childHandler(children).bind(ANY_PORT).sync().channel();
    }
}
