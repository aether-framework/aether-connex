package de.splatgames.aether.connex.examples.docs.diagnose;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.PipelineSlots;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.nio.NioServerSocketChannel;

import java.net.InetSocketAddress;
import java.util.concurrent.TimeUnit;

/** A collector that counts connections, readings and refusals. */
final class MeasuredServer implements AutoCloseable {

    private final MultiThreadIoEventLoopGroup group;
    private final Channel listening;

    MeasuredServer(final Protocol protocol, final StationCounters counters) {
        final ConnexChannel connex = ConnexChannel.forProtocol(protocol,
                PacketDirection.TO_ACCEPTOR, StationProtocol.MAX_FRAME_LENGTH);
        this.group = new MultiThreadIoEventLoopGroup(NioIoHandler.newFactory());
        this.listening = new ServerBootstrap()
                .group(this.group)
                .channel(NioServerSocketChannel.class)
                .childHandler(initializer(connex, counters))
                .bind(Output.ANY_PORT).syncUninterruptibly().channel();
    }

    private static ChannelInitializer<Channel> initializer(
            final ConnexChannel connex, final StationCounters counters) {
        // @start region="measure-initializer"
        return new ChannelInitializer<>() {
            @Override
            protected void initChannel(Channel channel) {
                connex.install(channel, MeasuredCollector.listeners(
                        counters, login -> login.token().equals("secret")));
                channel.pipeline().addLast(
                        PipelineSlots.userSlot("refusal-counter"),
                        new MeasuredCollector.RefusalCounter(counters));
            }
        };
        // @end
    }

    InetSocketAddress address() {
        return (InetSocketAddress) this.listening.localAddress();
    }

    @Override
    public void close() {
        this.listening.close().syncUninterruptibly();
        this.group.shutdownGracefully(0, 2, TimeUnit.SECONDS).syncUninterruptibly();
    }
}
