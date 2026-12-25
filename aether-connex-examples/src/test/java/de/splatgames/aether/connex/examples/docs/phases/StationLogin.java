package de.splatgames.aether.connex.examples.docs.phases;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.LoginAnswerListener;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;

import java.util.function.Consumer;

/** The station during {@code login}: moves its own end on, then reports. */
// @start region="move-to-the-next-phase-station"
public record StationLogin(Connection connection, Consumer<String> log)
        implements LoginAnswerListener {

    @Override
    public void onLoginAccepted(LoginAccepted answer) {
        this.connection.enterPhase(StationProtocol.REPORTING);
        this.log.accept("In phase " + this.connection.phase().name());
        this.connection.send(new Reading(1, -125));
    }
}
// @end
