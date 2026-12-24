package de.splatgames.aether.connex.examples.docs.tls;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.LoginListener;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;

import java.util.function.Predicate;

/** The server end of a connection that starts in the clear. */
// @start region="start-tls-after-a-first-packet-late-collector"
record GreetingCollector(Connection connection, TlsSwitch encryption,
                         Predicate<Login> known)
        implements StartTlsListener, ConfirmationListener, LoginListener {

    @Override
    public void onStartTls(StartTls packet) {
        this.connection.send(new TlsReady());
        this.encryption.startTls(this.connection);
    }

    @Override
    public void onConfirmation(Confirmation packet) {
        var binding = this.encryption.binding(this.connection);
        binding.verify(packet.value());
        this.connection.send(new Confirmation(binding.confirmation()));
        this.connection.enterPhase(StationProtocol.LOGIN);
    }

    @Override
    public void onLogin(Login login) {
        if (!this.known.test(login)) {
            this.connection.close();
            return;
        }
        this.encryption.loggedIn();
        this.connection.send(new LoginAccepted(60));
    }
}
// @end
