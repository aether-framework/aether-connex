package de.splatgames.aether.connex.examples.docs.tutorial.part3;

// @start region="tutorial-3-collector"
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.connection.ConnectionAttributes;

import java.util.Map;

public final class Collector implements LoginListener, ReadingListener {

    private static final ConnectionAttributes.Key<String> STATION =
            ConnectionAttributes.Key.of("station", String.class);
    private static final Map<String, String> TOKENS =
            Map.of("north-pier", "secret");

    private final Connection connection;
    private final ReadingStore store;

    public Collector(Connection connection, ReadingStore store) {
        this.connection = connection;
        this.store = store;
    }

    @Override
    public void onLogin(Login login) {
        if (!login.token().equals(TOKENS.get(login.station()))) {
            connection.close();
            return;
        }
        connection.attributes().set(STATION, login.station());
        connection.send(new LoginAccepted(60));
        connection.enterPhase(StationProtocol.REPORTING);
    }

    @Override
    public void onReading(Reading reading) {
        String station = connection.attributes().get(STATION);
        store.store(station, reading.number(), reading.tenthsOfDegree());
        connection.send(new ReadingStored(reading.number()));
    }

    @Override
    public void onReport(Report report) {
        String station = connection.attributes().get(STATION);
        int number = report.firstNumber();
        for (int tenths : report.tenthsOfDegree()) {
            store.store(station, number, tenths);
            connection.send(new ReadingStored(number));
            number++;
        }
    }
}
// @end
