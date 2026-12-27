package de.splatgames.aether.connex.examples.docs.diagnose;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.PipelineSlots;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.connection.ListenerFactory;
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
import java.util.function.BiConsumer;

/** A collector with a bootstrap of its own, because it wants to see why a connection ends. */
final class CollectorWithFailureLog implements AutoCloseable {

    private final MultiThreadIoEventLoopGroup group;
    private final Channel listening;

    CollectorWithFailureLog(final InetSocketAddress address, final Protocol protocol,
                            final ListenerFactory listeners, final BiConsumer<String, Throwable> log) {
        final ConnexChannel connex = ConnexChannel.forProtocol(protocol,
                PacketDirection.TO_ACCEPTOR, StationProtocol.MAX_FRAME_LENGTH);
        this.group = new MultiThreadIoEventLoopGroup(NioIoHandler.newFactory());
        this.listening = new ServerBootstrap()
                .group(this.group)
                .channel(NioServerSocketChannel.class)
                .childHandler(initializer(connex, listeners, log))
                .bind(address).syncUninterruptibly().channel();
    }

    private static ChannelInitializer<Channel> initializer(
            final ConnexChannel connex, final ListenerFactory listeners,
            final BiConsumer<String, Throwable> log) {
        // @start region="handle-errors-initializer"
        return new ChannelInitializer<>() {
            @Override
            protected void initChannel(Channel channel) {
                Connection connection = connex.install(channel, listeners);
                channel.pipeline().addLast(
                        PipelineSlots.userSlot("failure-log"),
                        new FailureLog(connection, log));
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
