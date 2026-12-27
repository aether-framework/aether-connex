package de.splatgames.aether.connex.examples.docs.tls;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.SecurityLevel;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.crypto.CryptoHandover;
import de.splatgames.aether.connex.crypto.CryptoInstaller;
import de.splatgames.aether.connex.crypto.CryptoStage;
import de.splatgames.aether.connex.examples.docs.station.Collector;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;
import io.netty.channel.Channel;
import io.netty.channel.ChannelInitializer;

import java.util.function.Consumer;
import java.util.function.Predicate;

/** Prepares every accepted connection of a collector that asks its stations for a certificate. */
final class CertifiedChannel extends ChannelInitializer<Channel> {

    private final Protocol protocol =
            SecureProtocol.create(SecurityLevel.ENCRYPTED);
    private final ConnexChannel connex = ConnexChannel.forProtocol(
            this.protocol, PacketDirection.TO_ACCEPTOR, StationProtocol.MAX_FRAME_LENGTH);
    private final CryptoStage tls;
    private final Predicate<Login> known;
    private final Consumer<Reading> store;
    private final Consumer<String> failures;

    CertifiedChannel(final CryptoStage tls, final Predicate<Login> known, final Consumer<Reading> store,
                     final Consumer<String> failures) {
        this.tls = tls;
        this.known = known;
        this.store = store;
        this.failures = failures;
    }

    // @start region="start-tls-after-a-first-packet-same-name"
    @Override
    protected void initChannel(Channel accepted) {
        CryptoInstaller.handOverBeforeInstalling(accepted, this.protocol,
                this.tls, CryptoHandover.Role.ACCEPTOR);
        Predicate<Login> admitted = login ->
                ClientCertificates.belongsTo(accepted, login)
                        && this.known.test(login);
        this.connex.install(accepted, (phase, connection) ->
                new Collector(connection, admitted, this.store));
        accepted.pipeline().addLast(new ConnectionFailures(this.failures));
    }
    // @end
}
