package de.splatgames.aether.connex.examples.docs.tls;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.LoginAnswerListener;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;

import java.util.concurrent.CompletableFuture;

/** The client end of a connection that starts in the clear. */
// @start region="start-tls-after-a-first-packet-late-station"
record GreetingStation(Connection connection, TlsSwitch encryption,
                       CompletableFuture<LoginAccepted> ready)
        implements TlsReadyListener, ConfirmationListener, LoginAnswerListener {

    @Override
    public void onTlsReady(TlsReady packet) {
        this.encryption.startTls(this.connection);
        this.encryption.tls().handshakeFuture().addListener(handshake -> {
            if (handshake.isSuccess()) {
                this.connection.send(new Confirmation(this.encryption
                        .binding(this.connection).confirmation()));
            }
        });
    }

    @Override
    public void onConfirmation(Confirmation packet) {
        this.encryption.binding(this.connection).verify(packet.value());
        this.connection.enterPhase(StationProtocol.LOGIN);
        this.connection.send(new Login("north-pier", "secret"));
    }

    @Override
    public void onLoginAccepted(LoginAccepted answer) {
        this.encryption.loggedIn();
        this.ready.complete(answer);
    }
}
// @end
