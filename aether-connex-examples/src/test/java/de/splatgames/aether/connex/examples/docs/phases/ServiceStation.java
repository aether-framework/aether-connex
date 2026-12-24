package de.splatgames.aether.connex.examples.docs.phases;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.examples.docs.station.ReadingAnswerListener;
import de.splatgames.aether.connex.examples.docs.station.ReadingStored;

import java.util.function.Consumer;

/** The station: sends its last packet of {@code reporting}, then moves. */
public record ServiceStation(Connection connection, Consumer<ReadingStored> stored)
        implements ReadingAnswerListener, StartServiceListener {

    // @start region="split-a-protocol-into-phases-station"
    @Override
    public void onStartService(StartService packet) {
        this.connection.send(new ServiceReady());
        this.connection.enterPhase(ServiceProtocol.SERVICE);
    }
    // @end

    @Override
    public void onReadingStored(final ReadingStored answer) {
        this.stored.accept(answer);
    }
}
