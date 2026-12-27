package de.splatgames.aether.connex.examples.docs.netty;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.LoginListener;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.handler.codec.LineBasedFrameDecoder;
import io.netty.handler.codec.string.StringDecoder;

import java.nio.charset.StandardCharsets;

/** The server end of a connection that logs in with Connex and goes on with lines of text. */
// @start region="hand-a-connection-to-another-protocol-server"
public final class LineCollector implements LoginListener {

    private final ConnexChannel connex;
    private final Channel channel;
    private final Connection connection;
    private final ChannelHandler lines;
    private boolean decided;

    public LineCollector(ConnexChannel connex, Channel channel,
                         Connection connection, ChannelHandler lines) {
        this.connex = connex;
        this.channel = channel;
        this.connection = connection;
        this.lines = lines;
    }

    @Override
    public void onLogin(Login login) {
        if (this.decided) {
            return;
        }
        this.decided = true;
        if (!login.equals(new Login("north-pier", "secret"))) {
            this.connection.close();
            return;
        }
        this.connection.send(new LoginAccepted(60));
        this.channel.pipeline().addLast(
                new LineBasedFrameDecoder(256, true, true),
                new StringDecoder(StandardCharsets.UTF_8), this.lines);
        this.connex.uninstall(this.channel);
    }
}
// @end
