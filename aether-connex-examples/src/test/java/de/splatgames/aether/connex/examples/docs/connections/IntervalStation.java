package de.splatgames.aether.connex.examples.docs.connections;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.LoginAnswerListener;
import de.splatgames.aether.connex.examples.docs.station.ReadingAnswerListener;
import de.splatgames.aether.connex.examples.docs.station.ReadingStored;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;

import java.util.function.Consumer;
import java.util.function.IntConsumer;

/** The client end that follows a new interval. */
public final class IntervalStation implements LoginAnswerListener, ReadingAnswerListener, NewIntervalListener {

    private final Connection connection;
    private final Consumer<LoginAccepted> ready;
    private final IntConsumer useInterval;

    public IntervalStation(Connection connection, Consumer<LoginAccepted> ready, IntConsumer useInterval) {
        this.connection = connection;
        this.ready = ready;
        this.useInterval = useInterval;
    }

    @Override
    public void onLoginAccepted(LoginAccepted answer) {
        this.connection.enterPhase(StationProtocol.REPORTING);
        this.ready.accept(answer);
    }

    @Override
    public void onReadingStored(ReadingStored answer) {
        // This station does not wait for the answer.
    }

    // @start region="send-to-many-connections-station"
    @Override
    public void onNewInterval(NewInterval change) {
        this.useInterval.accept(change.secondsBetweenReadings());
    }
    // @end
}
