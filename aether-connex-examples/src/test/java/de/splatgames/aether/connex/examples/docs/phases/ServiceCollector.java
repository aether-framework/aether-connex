package de.splatgames.aether.connex.examples.docs.phases;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.ReadingListener;
import de.splatgames.aether.connex.examples.docs.station.ReadingStored;

import java.util.function.Consumer;

/** The collector: stays in {@code reporting} until the station is ready. */
public record ServiceCollector(Connection connection, Consumer<Reading> store, Runnable inService)
        implements ReadingListener, ServiceReadyListener {

    @Override
    public void onReading(final Reading reading) {
        this.store.accept(reading);
        this.connection.send(new ReadingStored(reading.number()));
        if (reading.number() == 1) {
            this.connection.send(new StartService());
        }
    }

    // @start region="split-a-protocol-into-phases-collector"
    @Override
    public void onServiceReady(ServiceReady packet) {
        this.connection.enterPhase(ServiceProtocol.SERVICE);
        this.inService.run();
    }
    // @end
}
