package de.splatgames.aether.connex.examples.docs.compression;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.PipelineSlots;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.examples.docs.tls.ConnectionFailures;
import io.netty.channel.Channel;

import java.util.function.BiFunction;
import java.util.function.Consumer;

/** Installs a protocol together with the compression of its packets. */
public final class CompressedChannel {

    private CompressedChannel() {
    }

    // @start region="compress-packets-install"
    static Connection install(ConnexChannel connex, Channel channel,
            BiFunction<Connection, CompressionHandler, PacketListener> listeners,
            Consumer<Throwable> failures) {
        CompressionHandler compression = new CompressionHandler();
        Connection connection = connex.install(channel,
                (phase, established) -> listeners.apply(established, compression));
        channel.pipeline().addBefore(PipelineSlots.PACKET_DISPATCHER,
                PipelineSlots.USER_HANDLER, compression);
        channel.pipeline().addLast(new ConnectionFailures(failures));
        return connection;
    }
    // @end
}
