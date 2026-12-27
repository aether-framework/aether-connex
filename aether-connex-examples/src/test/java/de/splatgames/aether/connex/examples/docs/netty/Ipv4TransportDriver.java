package de.splatgames.aether.connex.examples.docs.netty;

import de.splatgames.aether.connex.transport.TransportDriver;
import io.netty.channel.Channel;
import io.netty.channel.IoHandlerFactory;
import io.netty.channel.ServerChannel;
import io.netty.channel.nio.NioIoHandler;

/** Java NIO on sockets that speak IPv4 only. */
// @start region="write-a-transport-driver-driver"
public final class Ipv4TransportDriver implements TransportDriver {

    @Override
    public String name() {
        return "nio-ipv4";
    }

    @Override
    public int preference() {
        return PREFERENCE_PORTABLE - 1;
    }

    @Override
    public boolean isAvailable() {
        return true;
    }

    @Override
    public Throwable unavailabilityCause() {
        return null;
    }

    @Override
    public IoHandlerFactory ioHandlerFactory() {
        return NioIoHandler.newFactory();
    }

    @Override
    public Class<? extends ServerChannel> serverChannelType() {
        return Ipv4ServerChannel.class;
    }

    @Override
    public Class<? extends Channel> clientChannelType() {
        return Ipv4Channel.class;
    }
}
// @end
