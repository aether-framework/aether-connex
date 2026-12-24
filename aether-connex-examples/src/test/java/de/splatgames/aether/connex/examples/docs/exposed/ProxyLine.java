package de.splatgames.aether.connex.examples.docs.exposed;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.api.connection.ConnectionAttributes;
import de.splatgames.aether.connex.api.connection.ListenerFactory;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.ByteToMessageDecoder;

import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** Reads the line with the address of the station that a load balancer sends first, then installs the protocol. */
// @start region="load-balancer-proxy-line"
public final class ProxyLine extends ByteToMessageDecoder {

    public static final ConnectionAttributes.Key<InetAddress> STATION_ADDRESS =
            ConnectionAttributes.Key.of("station-address", InetAddress.class);
    private static final int MAX_LINE_BYTES = 107;

    private final ConnexChannel connex;
    private final ListenerFactory listeners;

    public ProxyLine(ConnexChannel connex, ListenerFactory listeners) {
        this.connex = connex;
        this.listeners = listeners;
    }

    // @end
    // @start region="load-balancer-proxy-line-decode"
    @Override
    protected void decode(ChannelHandlerContext context, ByteBuf in,
                          List<Object> out) {
        int bytes = in.bytesBefore(
                Math.min(in.readableBytes(), MAX_LINE_BYTES), (byte) '\n');
        if (bytes < 0 && in.readableBytes() < MAX_LINE_BYTES) {
            return;
        }
        String[] words = bytes < 0 ? new String[0] : in.readString(
                bytes + 1, StandardCharsets.US_ASCII).trim().split(" ");
        if (words.length != 6 || !words[0].equals("PROXY")) {
            in.skipBytes(in.readableBytes());
            context.close();
            return;
        }
        InetAddress station = InetAddress.ofLiteral(words[2]);
        this.connex.install(context.channel(), (phase, connection) -> {
            connection.attributes().set(STATION_ADDRESS, station);
            return this.listeners.listenerFor(phase, connection);
        });
        context.pipeline().remove(this);
    }
    // @end
}
