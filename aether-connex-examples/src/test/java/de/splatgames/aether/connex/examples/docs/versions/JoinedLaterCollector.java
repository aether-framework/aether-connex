package de.splatgames.aether.connex.examples.docs.versions;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.LoginListener;

import java.util.function.Consumer;
import java.util.function.Predicate;

/** The server end of {@link JoinedLaterProtocol}. */
public final class JoinedLaterCollector
        implements HelloListener, LoginListener, ReadingListener {

    private final Connection connection;
    private final Predicate<Login> known;
    private final Consumer<Reading> store;
    private boolean decided;

    public JoinedLaterCollector(Connection connection, Predicate<Login> known, Consumer<Reading> store) {
        this.connection = connection;
        this.known = known;
        this.store = store;
    }

    @Override
    public void onHello(Hello hello) {
        if (hello.version() < 2) {
            this.connection.send(new Welcome(0));
            this.connection.close();
            return;
        }
        this.connection.send(new Welcome(2));
        this.connection.enterPhase(JoinedLaterProtocol.LOGIN_2);
    }

    // @start region="agree-version-added-later-login"
    @Override
    public void onLogin(Login login) {
        if (this.decided) {
            return;
        }
        this.decided = true;
        if (!this.known.test(login)) {
            this.connection.close();
            return;
        }
        boolean saidHello =
                this.connection.phase().equals(JoinedLaterProtocol.LOGIN_2);
        this.connection.send(new LoginAccepted(60));
        this.connection.enterPhase(saidHello
                ? JoinedLaterProtocol.REPORTING_2
                : JoinedLaterProtocol.REPORTING_1);
    }
    // @end

    @Override
    public void onReading(Reading reading) {
        this.store.accept(reading);
        this.connection.send(new ReadingStored(reading.number(), 60));
    }
}
