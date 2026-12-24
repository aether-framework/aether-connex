package de.splatgames.aether.connex.examples.docs.connections;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.examples.docs.login.LoginCheck;

/** The server end after the login: answers every number, also one that it has already. */
// @start region="reconnect-after-a-lost-connection-session"
public final class NumberedSession implements NumberedReadingListener {

    private static final System.Logger LOG =
            System.getLogger(NumberedSession.class.getName());

    private final Connection connection;
    private final ReadingStore store;

    public NumberedSession(Connection connection, ReadingStore store) {
        this.connection = connection;
        this.store = store;
    }

    @Override
    public void onNumberedReading(NumberedReading reading) {
        String station = this.connection.attributes().get(LoginCheck.STATION);
        boolean stored = true;
        try {
            this.store.storeOnce(station, reading);
        } catch (RuntimeException failure) {
            LOG.log(System.Logger.Level.WARNING, "Refused " + reading, failure);
            stored = false;
        }
        this.connection.send(new NumberedAnswer(reading.number(), stored));
    }
}
// @end
