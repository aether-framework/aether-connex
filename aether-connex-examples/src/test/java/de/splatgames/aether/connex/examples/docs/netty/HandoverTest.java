package de.splatgames.aether.connex.examples.docs.netty;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.examples.docs.station.Collector;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.LoginAnswerListener;
import de.splatgames.aether.connex.examples.docs.station.LoginListener;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;
import io.netty.bootstrap.Bootstrap;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class HandoverTest {

    private static final InetSocketAddress ANY_PORT =
            new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);

    // @start region="hand-a-connection-to-another-protocol-table"
    static Protocol loginOnly() {
        return new PacketRegistry()
                .declarePhase(StationProtocol.LOGIN)
                .declareInitialPhase(StationProtocol.LOGIN)
                .register(StationProtocol.LOGIN,
                        PacketDirection.TO_ACCEPTOR, 0,
                        Login.class, LoginListener.class, Login.CODEC)
                .register(StationProtocol.LOGIN,
                        PacketDirection.TO_INITIATOR, 0,
                        LoginAccepted.class, LoginAnswerListener.class,
                        LoginAccepted.CODEC)
                .build();
    }
    // @end

    @Test
    void linesOfTextArriveAfterTheLoginOnTheSameConnection() throws Exception {
        final BlockingQueue<String> lines = new LinkedBlockingQueue<>();
        final CompletableFuture<Connection> closed = new CompletableFuture<>();
        final Protocol protocol = loginOnly();
        final ConnexChannel server = ConnexChannel.forProtocol(protocol, PacketDirection.TO_ACCEPTOR,
                StationProtocol.MAX_FRAME_LENGTH);
        final ConnexChannel client = ConnexChannel.forProtocol(protocol, PacketDirection.TO_INITIATOR,
                StationProtocol.MAX_FRAME_LENGTH);
        final MultiThreadIoEventLoopGroup group = new MultiThreadIoEventLoopGroup(2, NioIoHandler.newFactory());
        try {
            final Channel listening = new ServerBootstrap().group(group).channel(NioServerSocketChannel.class)
                    .childHandler(new ChannelInitializer<Channel>() {
                        @Override
                        protected void initChannel(final Channel channel) {
                            // @start region="hand-a-connection-to-another-protocol-install"
                            server.install(channel, (phase, connection) ->
                                    new LineCollector(server, channel, connection,
                                            new LineHandler(lines::add)));
                            // @end
                        }
                    }).bind(ANY_PORT).sync().channel();
            final Channel channel = new Bootstrap().group(group).channel(NioSocketChannel.class)
                    .option(ChannelOption.AUTO_READ, false).handler(new ChannelInboundHandlerAdapter())
                    .connect(listening.localAddress()).sync().channel();
            final Connection station = channel.eventLoop().submit(() -> {
                final Connection connection = client.install(channel,
                        (phase, established) -> new LineStation(client, channel));
                channel.config().setAutoRead(true);
                return connection;
            }).sync().getNow();
            station.onClose(closed::complete);
            station.send(new Login("north-pier", "secret"));
            assertThat(lines.poll(5, TimeUnit.SECONDS)).isEqualTo("battery low");
            assertThat(lines.poll(5, TimeUnit.SECONDS)).isEqualTo("fan stopped");

            station.send(new Login("north-pier", "secret"));
            channel.writeAndFlush("done\n").sync();
            assertThat(lines.poll(5, TimeUnit.SECONDS)).isEqualTo("done");
            assertThatThrownBy(() -> channel.eventLoop().submit(() -> client.uninstall(channel)).sync())
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("carries no installation");
            assertThatThrownBy(() -> client.uninstall(channel)).isInstanceOf(IllegalStateException.class);
            station.close();
            assertThat(closed.get(5, TimeUnit.SECONDS)).isSameAs(station);
        } finally {
            group.shutdownGracefully(0, 5, TimeUnit.SECONDS).sync();
        }
    }

    @Test
    void aSecondProtocolCanTakeOverTheChannel() {
        final ConnexChannel first = ConnexChannel.forProtocol(loginOnly(), PacketDirection.TO_ACCEPTOR,
                StationProtocol.MAX_FRAME_LENGTH);
        final ConnexChannel second = ConnexChannel.forProtocol(StationProtocol.create(), PacketDirection.TO_ACCEPTOR,
                StationProtocol.MAX_FRAME_LENGTH);
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Connection old = first.install(channel, (phase, connection) -> (LoginListener) login -> { });
        first.uninstall(channel);
        final Connection next = second.install(channel,
                (phase, connection) -> new Collector(connection, login -> true, reading -> { }));
        assertThat(next).isNotSameAs(old);
        old.send(new LoginAccepted(1));
        channel.runPendingTasks();
        assertThat(channel.outboundMessages()).isEmpty();
        next.send(new LoginAccepted(1));
        assertThat(channel.outboundMessages()).isNotEmpty();
        channel.finishAndReleaseAll();
    }

    @Test
    void theWrongDirectionIsRefusedAtTheInstallation() {
        final ConnexChannel wrong = ConnexChannel.forProtocol(StationProtocol.create(), PacketDirection.TO_INITIATOR,
                StationProtocol.MAX_FRAME_LENGTH);
        final EmbeddedChannel channel = new EmbeddedChannel();
        assertThatThrownBy(() -> wrong.install(channel,
                (phase, connection) -> new Collector(connection, login -> true, reading -> { })))
                .isInstanceOf(IllegalArgumentException.class);
        channel.finishAndReleaseAll();
    }
}
