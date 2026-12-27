package de.splatgames.aether.connex.examples.docs.tls;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.crypto.CryptoHandover;
import de.splatgames.aether.connex.crypto.CryptoStage;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;
import io.netty.channel.Channel;
import io.netty.channel.ChannelInitializer;

import java.time.Duration;
import java.util.function.BiFunction;
import java.util.function.Consumer;

/** Prepares every accepted connection of a collector whose stations start in the clear. */
final class GreetingChannel extends ChannelInitializer<Channel> {

    private final ConnexChannel connex = ConnexChannel.forProtocol(GreetingProtocol.create(),
            PacketDirection.TO_ACCEPTOR, StationProtocol.MAX_FRAME_LENGTH);
    private final CryptoStage tls;
    private final Duration limit;
    private final BiFunction<Connection, TlsSwitch, PacketListener> listeners;
    private final Consumer<String> failures;

    GreetingChannel(final CryptoStage tls, final Duration limit,
                    final BiFunction<Connection, TlsSwitch, PacketListener> listeners,
                    final Consumer<String> failures) {
        this.tls = tls;
        this.limit = limit;
        this.listeners = listeners;
        this.failures = failures;
    }

    // @start region="start-tls-after-a-first-packet-install"
    @Override
    protected void initChannel(Channel accepted) {
        TlsSwitch encryption = TlsSwitch.on(accepted, this.tls,
                CryptoHandover.Role.ACCEPTOR, this.limit);
        this.connex.install(accepted, (phase, connection) ->
                this.listeners.apply(connection, encryption));
        accepted.pipeline().addLast(new ConnectionFailures(this.failures));
    }
    // @end
}
