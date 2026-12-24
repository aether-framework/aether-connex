package de.splatgames.aether.connex.examples.docs.tls;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.connection.ListenerFactory;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.SecurityLevel;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.crypto.CryptoHandover;
import de.splatgames.aether.connex.crypto.CryptoInstaller;
import de.splatgames.aether.connex.crypto.CryptoStage;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;
import de.splatgames.aether.connex.transport.TransportDriver;
import de.splatgames.aether.connex.transport.Transports;
import io.netty.bootstrap.Bootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** A client that speaks TLS from the first byte. */
// @start region="connect-a-client-with-tls-fields"
public final class SecureStation implements AutoCloseable {

    private final Protocol protocol =
            SecureProtocol.create(SecurityLevel.ENCRYPTED);
    private final ConnexChannel connex = ConnexChannel.forProtocol(
            this.protocol, PacketDirection.TO_INITIATOR,
            StationProtocol.MAX_FRAME_LENGTH);
    private final TransportDriver transport = Transports.select();
    private final EventLoopGroup group =
            new MultiThreadIoEventLoopGroup(1,
                    this.transport.ioHandlerFactory());
    private final CryptoStage tls;

    public SecureStation(CryptoStage tls) {
        this.tls = tls;
    }

    @Override
    public void close() {
        this.group.shutdownGracefully(0, 5, TimeUnit.SECONDS)
                .awaitUninterruptibly();
    }
    // @end

    // @start region="connect-a-client-with-tls-install"
    public Connection connect(String host, int port, ListenerFactory listeners,
                              Consumer<String> failures)
            throws IOException, InterruptedException, ExecutionException {
        Channel channel = open(host, port);
        try {
            return channel.eventLoop().submit(() -> {
                CryptoInstaller.handOverBeforeInstalling(channel, this.protocol,
                        this.tls, CryptoHandover.Role.INITIATOR);
                Connection connection = this.connex.install(channel, listeners);
                channel.pipeline().addLast(new ConnectionFailures(failures));
                channel.config().setAutoRead(true);
                return connection;
            }).get();
        } catch (InterruptedException | ExecutionException failure) {
            channel.close();
            throw failure;
        }
    }
    // @end

    // @start region="connect-a-client-with-tls-open"
    public Channel open(String host, int port)
            throws IOException, InterruptedException {
        ChannelFuture connected = new Bootstrap()
                .group(this.group)
                .channel(this.transport.clientChannelType())
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 5_000)
                .option(ChannelOption.AUTO_READ, false)
                .handler(new ChannelInboundHandlerAdapter())
                .connect(new InetSocketAddress(host, port));
        try {
            connected.await();
        } catch (InterruptedException stopped) {
            connected.channel().close();
            throw stopped;
        }
        if (!connected.isSuccess()) {
            throw new IOException("Cannot connect", connected.cause());
        }
        return connected.channel();
    }
    // @end
}
