package de.splatgames.aether.connex.examples.docs.tls;

import de.splatgames.aether.connex.crypto.CryptoStage;
import io.netty.buffer.ByteBufAllocator;
import io.netty.handler.ssl.SslContext;
import io.netty.handler.ssl.SslContextBuilder;

import java.net.InetSocketAddress;
import javax.net.ssl.SSLException;
import javax.net.ssl.TrustManager;

import static de.splatgames.aether.connex.examples.docs.tls.GreetingProtocol.CONFIRMING;

/** The stages of a protocol that starts TLS when it enters its second phase. */
public final class LateTls {

    private LateTls() {
    }

    // @start region="start-tls-after-a-first-packet-late-stages"
    public static CryptoStage collector(ServerKey own) throws SSLException {
        SslContext context = SslContextBuilder.forServer(own.key(), own.chain())
                .protocols("TLSv1.3")
                .build();
        return handover -> handover.entering().equals(CONFIRMING)
                ? context.newHandler(ByteBufAllocator.DEFAULT) : null;
    }

    public static CryptoStage station(TrustManager collectors)
            throws SSLException {
        SslContext context = SslContextBuilder.forClient()
                .trustManager(collectors)
                .endpointIdentificationAlgorithm("HTTPS")
                .protocols("TLSv1.3")
                .build();
        return handover -> {
            if (!handover.entering().equals(CONFIRMING)) {
                return null;
            }
            var peer = (InetSocketAddress) handover.remoteAddress();
            return context.newHandler(ByteBufAllocator.DEFAULT,
                    peer.getHostString(), peer.getPort());
        };
    }
    // @end
}
