package de.splatgames.aether.connex.examples.docs.exposed;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.SecurityLevel;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.crypto.CryptoHandover;
import de.splatgames.aether.connex.crypto.CryptoInstaller;
import de.splatgames.aether.connex.crypto.CryptoStage;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;
import de.splatgames.aether.connex.examples.docs.tls.ConnectionFailures;
import de.splatgames.aether.connex.examples.docs.tls.SecureProtocol;
import io.netty.channel.Channel;
import io.netty.channel.ChannelInitializer;

import java.net.InetAddress;
import java.util.function.Consumer;

/** Prepares every connection that comes through the load balancer: the line, then TLS, then the protocol. */
public final class BalancedChannel extends ChannelInitializer<Channel> {

    private final Protocol protocol =
            SecureProtocol.create(SecurityLevel.ENCRYPTED);
    private final ConnexChannel connex = ConnexChannel.forProtocol(
            this.protocol, PacketDirection.TO_ACCEPTOR, StationProtocol.MAX_FRAME_LENGTH);
    private final CryptoStage tls;
    private final Doorkeeper door;
    private final Consumer<String> failures;

    public BalancedChannel(CryptoStage tls, Doorkeeper door, Consumer<String> failures) {
        this.tls = tls;
        this.door = door;
        this.failures = failures;
    }

    // @start region="load-balancer-install"
    @Override
    protected void initChannel(Channel accepted) {
        accepted.pipeline().addLast(new ProxyLine(this.door, this::install));
    }

    private void install(Channel accepted, InetAddress station) {
        CryptoInstaller.handOverBeforeInstalling(accepted, this.protocol,
                this.tls, CryptoHandover.Role.ACCEPTOR);
        this.connex.install(accepted, (phase, connection) -> {
            connection.attributes().set(
                    ConnectionLimits.STATION_ADDRESS, station);
            return this.door.listenerFor(phase, connection);
        });
        accepted.pipeline().addLast(new ConnectionFailures(this.failures));
    }
    // @end
}
