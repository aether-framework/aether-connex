package de.splatgames.aether.connex.examples.docs.netty;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.LoginAnswerListener;
import io.netty.channel.Channel;
import io.netty.handler.codec.string.StringEncoder;

import java.nio.charset.StandardCharsets;

/** The client end of a connection that logs in with Connex and goes on with lines of text. */
// @start region="hand-a-connection-to-another-protocol-client"
public final class LineStation implements LoginAnswerListener {

    private final ConnexChannel connex;
    private final Channel channel;

    public LineStation(ConnexChannel connex, Channel channel) {
        this.connex = connex;
        this.channel = channel;
    }

    @Override
    public void onLoginAccepted(LoginAccepted answer) {
        this.connex.uninstall(this.channel);
        this.channel.pipeline().addLast(
                new StringEncoder(StandardCharsets.UTF_8));
        this.channel.writeAndFlush("battery low\nfan stopped\n");
    }
}
// @end
