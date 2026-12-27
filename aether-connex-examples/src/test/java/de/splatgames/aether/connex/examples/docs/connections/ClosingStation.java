package de.splatgames.aether.connex.examples.docs.connections;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.LoginAnswerListener;
import de.splatgames.aether.connex.examples.docs.station.ReadingAnswerListener;
import de.splatgames.aether.connex.examples.docs.station.ReadingStored;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;

import java.util.function.Consumer;

/** The client end that passes on why its login was refused. */
public final class ClosingStation implements LoginAnswerListener, LoginRefusedListener, ReadingAnswerListener {

    private final Connection connection;
    private final Consumer<String> refused;

    public ClosingStation(Connection connection, Consumer<String> refused) {
        this.connection = connection;
        this.refused = refused;
    }

    // @start region="close-and-notice-a-close-refused"
    @Override
    public void onLoginRefused(LoginRefused refusal) {
        this.refused.accept(refusal.reason());
    }
    // @end

    @Override
    public void onLoginAccepted(LoginAccepted answer) {
        this.connection.enterPhase(StationProtocol.REPORTING);
    }

    @Override
    public void onReadingStored(ReadingStored answer) {
        // This station does not wait for the answer.
    }
}
