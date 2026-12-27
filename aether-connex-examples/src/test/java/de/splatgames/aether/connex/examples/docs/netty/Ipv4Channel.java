package de.splatgames.aether.connex.examples.docs.netty;

import io.netty.channel.socket.SocketProtocolFamily;
import io.netty.channel.socket.nio.NioSocketChannel;

import java.nio.channels.spi.SelectorProvider;

/** A client socket that speaks IPv4 only. */
// @start region="write-a-transport-driver-client-channel"
public final class Ipv4Channel extends NioSocketChannel {

    public Ipv4Channel() {
        super(SelectorProvider.provider(), SocketProtocolFamily.INET);
    }
}
// @end
