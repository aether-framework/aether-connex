package de.splatgames.aether.connex.examples.docs.netty;

import io.netty.channel.socket.SocketProtocolFamily;
import io.netty.channel.socket.nio.NioServerSocketChannel;

import java.nio.channels.spi.SelectorProvider;

/** A listening socket that speaks IPv4 only. */
// @start region="write-a-transport-driver-server-channel"
public final class Ipv4ServerChannel extends NioServerSocketChannel {

    public Ipv4ServerChannel() {
        super(SelectorProvider.provider(), SocketProtocolFamily.INET);
    }
}
// @end
