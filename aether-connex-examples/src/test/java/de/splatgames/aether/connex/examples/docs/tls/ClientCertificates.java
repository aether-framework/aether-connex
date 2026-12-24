package de.splatgames.aether.connex.examples.docs.tls;

import de.splatgames.aether.connex.PipelineSlots;
import de.splatgames.aether.connex.crypto.CryptoStage;
import de.splatgames.aether.connex.examples.docs.station.Login;
import io.netty.buffer.ByteBufAllocator;
import io.netty.channel.Channel;
import io.netty.handler.ssl.ClientAuth;
import io.netty.handler.ssl.SslContext;
import io.netty.handler.ssl.SslContextBuilder;
import io.netty.handler.ssl.SslHandler;

import java.net.InetSocketAddress;
import java.security.cert.X509Certificate;
import java.util.List;
import javax.naming.InvalidNameException;
import javax.naming.ldap.LdapName;
import javax.naming.ldap.Rdn;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.TrustManager;

/** TLS from the first byte, in which both ends present a certificate. */
public final class ClientCertificates {

    private ClientCertificates() {
    }

    // @start region="start-tls-after-a-first-packet-collector-stage"
    public static CryptoStage collector(ServerKey own, TrustManager stations)
            throws SSLException {
        SslContext context = SslContextBuilder.forServer(own.key(), own.chain())
                .trustManager(stations)
                .clientAuth(ClientAuth.REQUIRE)
                .protocols("TLSv1.3")
                .build();
        return handover -> handover.leaving() == null
                ? context.newHandler(ByteBufAllocator.DEFAULT) : null;
    }
    // @end

    // @start region="start-tls-after-a-first-packet-station-stage"
    public static CryptoStage station(ServerKey own, TrustManager collectors)
            throws SSLException {
        SslContext context = SslContextBuilder.forClient()
                .keyManager(own.key(), own.chain())
                .trustManager(collectors)
                .endpointIdentificationAlgorithm("HTTPS")
                .protocols("TLSv1.3")
                .build();
        return handover -> {
            if (handover.leaving() != null) {
                return null;
            }
            var peer = (InetSocketAddress) handover.remoteAddress();
            return context.newHandler(ByteBufAllocator.DEFAULT,
                    peer.getHostString(), peer.getPort());
        };
    }
    // @end

    // @start region="start-tls-after-a-first-packet-name"
    /** Whether the certificate of the peer names the station of the login. */
    static boolean belongsTo(Channel channel, Login login) {
        try {
            return commonNames(channel).equals(List.of(login.station()));
        } catch (SSLPeerUnverifiedException | InvalidNameException missing) {
            return false;
        }
    }

    /** The certificate of a station has exactly one common name (CN). */
    static List<Object> commonNames(Channel channel)
            throws SSLPeerUnverifiedException, InvalidNameException {
        SslHandler tls = (SslHandler) channel.pipeline()
                .get(PipelineSlots.ENCRYPTION_HANDOVER);
        X509Certificate certificate = (X509Certificate) tls.engine().getSession()
                .getPeerCertificates()[0];
        LdapName owner = new LdapName(
                certificate.getSubjectX500Principal().getName());
        return owner.getRdns().stream()
                .filter(part -> part.getType().equalsIgnoreCase("CN"))
                .map(Rdn::getValue)
                .toList();
    }
    // @end
}
