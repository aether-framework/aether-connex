package de.splatgames.aether.connex.examples.docs.tls;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.api.connection.ListenerFactory;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.SecurityLevel;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.crypto.CryptoHandover;
import de.splatgames.aether.connex.crypto.CryptoInstaller;
import de.splatgames.aether.connex.crypto.CryptoStage;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;
import io.netty.channel.Channel;
import io.netty.channel.ChannelInitializer;

import java.util.function.Consumer;

/** Prepares every accepted connection: first TLS, then the protocol. */
// @start region="encrypt-a-server-with-tls-channel"
final class CollectorChannel extends ChannelInitializer<Channel> {

    private final Protocol protocol =
            SecureProtocol.create(SecurityLevel.ENCRYPTED);
    private final ConnexChannel connex = ConnexChannel.forProtocol(
            this.protocol, PacketDirection.TO_ACCEPTOR,
            StationProtocol.MAX_FRAME_LENGTH);
    private final CryptoStage tls;
    private final ListenerFactory listeners;
    private final Consumer<String> failures;

    CollectorChannel(CryptoStage tls, ListenerFactory listeners,
                     Consumer<String> failures) {
        this.tls = tls;
        this.listeners = listeners;
        this.failures = failures;
    }

    @Override
    protected void initChannel(Channel accepted) {
        CryptoInstaller.handOverBeforeInstalling(accepted, this.protocol,
                this.tls, CryptoHandover.Role.ACCEPTOR);
        this.connex.install(accepted, this.listeners);
        accepted.pipeline().addLast(new ConnectionFailures(this.failures));
    }
}
// @end
