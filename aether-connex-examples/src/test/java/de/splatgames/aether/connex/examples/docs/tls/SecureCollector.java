package de.splatgames.aether.connex.examples.docs.tls;

import de.splatgames.aether.connex.api.connection.ListenerFactory;
import de.splatgames.aether.connex.crypto.CryptoStage;
import de.splatgames.aether.connex.transport.TransportDriver;
import de.splatgames.aether.connex.transport.Transports;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** A server that speaks TLS from the first byte. */
public final class SecureCollector implements AutoCloseable {

    // @start region="encrypt-a-server-with-tls-server"
    private final TransportDriver transport = Transports.select();
    private final EventLoopGroup group =
            new MultiThreadIoEventLoopGroup(this.transport.ioHandlerFactory());
    private final ChannelFuture listening;

    public SecureCollector(InetSocketAddress address, CryptoStage tls,
                           ListenerFactory listeners, Consumer<Throwable> failures)
            throws IOException {
        this(address, new CollectorChannel(tls, listeners, failures));
    }

    public SecureCollector(InetSocketAddress address,
                           ChannelInitializer<Channel> connections)
            throws IOException {
        this.listening = new ServerBootstrap()
                .group(this.group)
                .channel(this.transport.serverChannelType())
                .childHandler(connections)
                .bind(address)
                .awaitUninterruptibly();
        if (!this.listening.isSuccess()) {
            this.group.shutdownGracefully();
            throw new IOException("Cannot listen", this.listening.cause());
        }
    }

    @Override
    public void close() {
        this.listening.channel().close().awaitUninterruptibly();
        this.group.shutdownGracefully(0, 5, TimeUnit.SECONDS)
                .awaitUninterruptibly();
    }
    // @end

    public int port() {
        return ((InetSocketAddress) this.listening.channel().localAddress()).getPort();
    }
}
