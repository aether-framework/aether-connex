package de.splatgames.aether.connex.examples.docs.connections;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.LoginAnswerListener;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;

import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/** The client end: completes {@code ready} after the login and passes on each answer. */
// @start region="reconnect-after-a-lost-connection-station"
public final class NumberedStation
        implements LoginAnswerListener, NumberedAnswerListener {

    private final Connection connection;
    private final CompletableFuture<LoginAccepted> ready;
    private final Consumer<NumberedAnswer> answered;

    public NumberedStation(Connection connection,
                           CompletableFuture<LoginAccepted> ready,
                           Consumer<NumberedAnswer> answered) {
        this.connection = connection;
        this.ready = ready;
        this.answered = answered;
    }

    @Override
    public void onLoginAccepted(LoginAccepted answer) {
        this.connection.enterPhase(StationProtocol.REPORTING);
        this.ready.complete(answer);
    }

    @Override
    public void onNumberedAnswer(NumberedAnswer answer) {
        this.answered.accept(answer);
    }
}
// @end
