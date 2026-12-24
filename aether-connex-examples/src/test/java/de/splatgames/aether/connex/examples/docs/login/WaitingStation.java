package de.splatgames.aether.connex.examples.docs.login;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.LoginAnswerListener;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;

/** The station of an offloaded {@code login}. */
public record WaitingStation(Connection connection) implements LoginAnswerListener {

    // @start region="let-only-known-peers-in-waiting-station"
    @Override
    public void onLoginAccepted(LoginAccepted answer) {
        this.connection.requestPhase(StationProtocol.REPORTING);
        this.connection.send(new Reading(1, -125));
    }
    // @end
}
