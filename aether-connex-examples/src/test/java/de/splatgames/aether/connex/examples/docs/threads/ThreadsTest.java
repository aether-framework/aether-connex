package de.splatgames.aether.connex.examples.docs.threads;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.examples.docs.station.Collector;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.ReadingStored;
import de.splatgames.aether.connex.examples.docs.station.Station;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;

import static org.assertj.core.api.Assertions.assertThat;

@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class ThreadsTest {

    private static final InetSocketAddress ANY_PORT =
            new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);

    @Test
    void factoryListenerAndCloseListenerRunOnTheSameThread() throws Exception {
        final Map<String, Thread> ranOn = new ConcurrentHashMap<>();
        final CountDownLatch closed = new CountDownLatch(1);
        final CompletableFuture<Connection> accepted = new CompletableFuture<>();
        final Protocol protocol = StationProtocol.create();
        try (Connex.Server server = Connex.server(protocol, ANY_PORT, StationProtocol.MAX_FRAME_LENGTH,
                (phase, connection) -> {
                    ranOn.put("factory", Thread.currentThread());
                    if (accepted.complete(connection)) {
                        connection.onClose(ended -> {
                            ranOn.put("close listener", Thread.currentThread());
                            closed.countDown();
                        });
                    }
                    return new Collector(connection, login -> {
                        ranOn.put("listener", Thread.currentThread());
                        return true;
                    }, reading -> { });
                })) {
            final Connection station = connect(protocol, server.localAddress(), new LinkedBlockingQueue<>());
            station.close();
            assertThat(closed.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(ranOn).containsOnlyKeys("factory", "listener", "close listener");
            assertThat(ranOn.values()).containsOnly(ranOn.get("factory")).doesNotContain(Thread.currentThread());

            final CompletableFuture<Thread> late = new CompletableFuture<>();
            accepted.get(5, TimeUnit.SECONDS).onClose(ended -> late.complete(Thread.currentThread()));
            assertThat(late.getNow(null)).isSameAs(Thread.currentThread());
        }
    }

    @Test
    void everyStationIsCountedByItsOwnListener() throws Exception {
        final LongAdder allStations = new LongAdder();
        final BlockingQueue<ReadingCounter> counters = new LinkedBlockingQueue<>();
        final Protocol protocol = StationProtocol.create();
        try (Connex.Server server = Connex.server(protocol, ANY_PORT, StationProtocol.MAX_FRAME_LENGTH,
                (phase, connection) -> {
                    if (phase.equals(StationProtocol.LOGIN)) {
                        return new Collector(connection, login -> true, reading -> { });
                    }
                    final ReadingCounter counter = new ReadingCounter(connection, allStations);
                    counters.add(counter);
                    return counter;
                })) {
            for (int station = 0; station < 2; station++) {
                final BlockingQueue<ReadingStored> answers = new LinkedBlockingQueue<>();
                final Connection connection = connect(protocol, server.localAddress(), answers);
                for (int number = 1; number <= 100; number++) {
                    connection.send(new Reading(number, 0));
                }
                for (int number = 1; number <= 100; number++) {
                    assertThat(answers.poll(5, TimeUnit.SECONDS)).isEqualTo(new ReadingStored(number));
                }
                connection.close();
            }
        }
        assertThat(allStations.sum()).isEqualTo(200);
        assertThat(counters).hasSize(2).allMatch(counter -> counter.thisStation() == 100);
    }

    @Test
    void aListenerThatWaitsStopsTheOtherConnectionsOfItsEventLoop() throws Exception {
        final CountDownLatch waiting = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final Protocol protocol = StationProtocol.create();
        final ConnexChannel connex = ConnexChannel.forProtocol(protocol, PacketDirection.TO_ACCEPTOR,
                StationProtocol.MAX_FRAME_LENGTH);
        final MultiThreadIoEventLoopGroup oneLoop = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
        try {
            final Channel listening = new ServerBootstrap().group(oneLoop).channel(NioServerSocketChannel.class)
                    .childHandler(new ChannelInitializer<Channel>() {
                        @Override
                        protected void initChannel(final Channel channel) {
                            connex.install(channel, (phase, connection) -> new Collector(connection, login -> true,
                                    reading -> {
                                        waiting.countDown();
                                        awaitQuietly(release);
                                    }));
                        }
                    }).bind(ANY_PORT).sync().channel();
            final InetSocketAddress address = (InetSocketAddress) listening.localAddress();
            final BlockingQueue<ReadingStored> first = new LinkedBlockingQueue<>();
            final BlockingQueue<ReadingStored> second = new LinkedBlockingQueue<>();
            final Connection slow = connect(protocol, address, first);
            final Connection other = connect(protocol, address, second);
            slow.send(new Reading(1, 0));
            assertThat(waiting.await(5, TimeUnit.SECONDS)).isTrue();
            other.send(new Reading(1, 0));
            assertThat(second.poll(300, TimeUnit.MILLISECONDS)).isNull();
            release.countDown();
            assertThat(second.poll(5, TimeUnit.SECONDS)).isEqualTo(new ReadingStored(1));
            slow.close();
            other.close();
        } finally {
            release.countDown();
            oneLoop.shutdownGracefully(0, 5, TimeUnit.SECONDS).sync();
        }
    }

    private static Connection connect(final Protocol protocol, final InetSocketAddress address,
                                      final BlockingQueue<ReadingStored> answers) throws Exception {
        final CompletableFuture<LoginAccepted> ready = new CompletableFuture<>();
        final Connection connection = Connex.client(protocol, address, StationProtocol.MAX_FRAME_LENGTH,
                (phase, established) -> new Station(established, ready, answers::add));
        connection.send(new Login("north-pier", "secret"));
        ready.get(5, TimeUnit.SECONDS);
        return connection;
    }

    private static void awaitQuietly(final CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (final InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
