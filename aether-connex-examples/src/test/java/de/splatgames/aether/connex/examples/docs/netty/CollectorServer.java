package de.splatgames.aether.connex.examples.docs.netty;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.api.connection.ListenerFactory;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;
import de.splatgames.aether.connex.transport.TransportDriver;
import de.splatgames.aether.connex.transport.Transports;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;

import java.net.InetSocketAddress;
import java.util.concurrent.TimeUnit;

/** The collector behind a server bootstrap of the application. */
public final class CollectorServer implements AutoCloseable {

    private final ConnexChannel connex;
    private final EventLoopGroup group;
    private final Channel listening;

    // @start region="use-your-own-netty-bootstrap-server"
    public CollectorServer(InetSocketAddress address,
                           ListenerFactory listeners)
            throws InterruptedException {
        this.connex = ConnexChannel.forProtocol(StationProtocol.create(),
                PacketDirection.TO_ACCEPTOR,
                StationProtocol.MAX_FRAME_LENGTH);
        TransportDriver transport = Transports.select();
        this.group = new MultiThreadIoEventLoopGroup(
                transport.ioHandlerFactory());
        try {
            this.listening = new ServerBootstrap()
                    .group(this.group)
                    .channel(transport.serverChannelType())
                    .option(ChannelOption.SO_BACKLOG, 256)
                    .childOption(ChannelOption.SO_KEEPALIVE, true)
                    .childHandler(new ChannelInitializer<Channel>() {
                        @Override
                        protected void initChannel(Channel channel) {
                            connex.install(channel, listeners);
                        }
                    })
                    .bind(address).sync().channel();
        } catch (Throwable failure) {
            this.group.shutdownGracefully();
            throw failure;
        }
    }
    // @end

    public InetSocketAddress localAddress() {
        return (InetSocketAddress) this.listening.localAddress();
    }

    // @start region="use-your-own-netty-bootstrap-close"
    @Override
    public void close() {
        this.listening.close().syncUninterruptibly();
        this.group.shutdownGracefully(0, 5, TimeUnit.SECONDS)
                .syncUninterruptibly();
        this.connex.shutdownOffloadedDelivery()
                .awaitUninterruptibly(5, TimeUnit.SECONDS);
    }
    // @end
}
