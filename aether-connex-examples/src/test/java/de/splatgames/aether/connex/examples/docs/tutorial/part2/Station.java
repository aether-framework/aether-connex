package de.splatgames.aether.connex.examples.docs.tutorial.part2;

// @start region="tutorial-2-station"
import de.splatgames.aether.connex.api.connection.Connection;

import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

public final class Station
        implements LoginAnswerListener, ReadingAnswerListener {

    private final Connection connection;
    private final CompletableFuture<LoginAccepted> ready;
    private final Consumer<ReadingStored> stored;

    public Station(Connection connection,
                   CompletableFuture<LoginAccepted> ready,
                   Consumer<ReadingStored> stored) {
        this.connection = connection;
        this.ready = ready;
        this.stored = stored;
    }

    @Override
    public void onLoginAccepted(LoginAccepted answer) {
        connection.enterPhase(StationProtocol.REPORTING);
        ready.complete(answer);
    }

    @Override
    public void onReadingStored(ReadingStored answer) {
        stored.accept(answer);
    }
}
// @end
