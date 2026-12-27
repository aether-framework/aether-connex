package de.splatgames.aether.connex.examples.docs.tls;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.PipelineSlots;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.crypto.CryptoHandover;
import de.splatgames.aether.connex.crypto.CryptoInstaller;
import de.splatgames.aether.connex.crypto.CryptoStage;
import de.splatgames.aether.connex.crypto.TranscriptBinding;
import io.netty.channel.Channel;
import io.netty.handler.ssl.SslHandler;

import java.time.Duration;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import static de.splatgames.aether.connex.examples.docs.tls.GreetingProtocol.CONFIRMING;

/** Starts TLS on a connection that has spoken in the clear. All methods run on its event loop. */
// @start region="start-tls-after-a-first-packet-limit"
record TlsSwitch(Channel channel, CryptoStage stage,
                 CryptoHandover.Role role, ScheduledFuture<?> deadline) {

    /** Closes the channel unless {@code loggedIn} is called in time. */
    static TlsSwitch on(Channel channel, CryptoStage stage,
                        CryptoHandover.Role role, Duration limit) {
        ScheduledFuture<?> deadline = channel.eventLoop().schedule(() -> {
            channel.close();
        }, limit.toMillis(), TimeUnit.MILLISECONDS);
        channel.closeFuture().addListener(closed -> deadline.cancel(false));
        return new TlsSwitch(channel, stage, role, deadline);
    }

    void loggedIn() {
        this.deadline.cancel(false);
    }
    // @end

    // @start region="start-tls-after-a-first-packet-switch"
    void startTls(Connection connection) {
        CryptoInstaller.handOverBeforeEntering(this.channel, connection,
                CONFIRMING, this.stage, this.role);
        connection.enterPhase(CONFIRMING);
    }
    // @end

    // @start region="start-tls-after-a-first-packet-binding"
    SslHandler tls() {
        return (SslHandler) this.channel.pipeline()
                .get(PipelineSlots.ENCRYPTION_HANDOVER);
    }

    TranscriptBinding binding(Connection connection) {
        return TranscriptBinding.over(tls().engine().getSession(),
                ConnexChannel.prologueDigest(connection));
    }
    // @end
}
