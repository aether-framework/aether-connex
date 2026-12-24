package de.splatgames.aether.connex.examples.docs.netty;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.connection.ListenerFactory;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;
import de.splatgames.aether.connex.transport.TransportDriver;
import de.splatgames.aether.connex.transport.Transports;
import io.netty.bootstrap.Bootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;

import java.net.InetSocketAddress;
import java.util.concurrent.TimeUnit;

/** Stations that share one event loop, behind a client bootstrap of the application. */
public final class StationClient implements AutoCloseable {

    // @start region="use-your-own-netty-bootstrap-client"
    private final ConnexChannel connex = ConnexChannel.forProtocol(
            StationProtocol.create(), PacketDirection.TO_INITIATOR,
            StationProtocol.MAX_FRAME_LENGTH);
    private final TransportDriver transport = Transports.select();
    private final EventLoopGroup group = new MultiThreadIoEventLoopGroup(
            1, this.transport.ioHandlerFactory());

    public Connection connect(InetSocketAddress address,
                              ListenerFactory listeners)
            throws InterruptedException {
        Channel channel = new Bootstrap()
                .group(this.group)
                .channel(this.transport.clientChannelType())
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 5_000)
                .option(ChannelOption.AUTO_READ, false)
                .handler(new ChannelInboundHandlerAdapter())
                .connect(address).sync().channel();
        try {
            return channel.eventLoop().submit(() -> {
                Connection connection =
                        this.connex.install(channel, listeners);
                channel.config().setAutoRead(true);
                return connection;
            }).sync().getNow();
        } catch (Throwable failure) {
            channel.close();
            throw failure;
        }
    }
    // @end

    @Override
    public void close() {
        this.group.shutdownGracefully(0, 5, TimeUnit.SECONDS)
                .syncUninterruptibly();
        this.connex.shutdownOffloadedDelivery()
                .awaitUninterruptibly(5, TimeUnit.SECONDS);
    }
}
