package de.splatgames.aether.connex.examples.docs.phases;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.LoginListener;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;

import java.util.function.Consumer;

/** The collector during {@code login}: answers, then moves its own end on. */
// @start region="move-to-the-next-phase-collector"
public record CollectorLogin(Connection connection, Consumer<String> log)
        implements LoginListener {

    @Override
    public void onLogin(Login login) {
        if (!login.token().equals("secret")) {
            this.connection.close();
            return;
        }
        this.log.accept(login.station() + " is logged in");
        this.connection.send(new LoginAccepted(60));
        this.connection.enterPhase(StationProtocol.REPORTING);
    }
}
// @end
