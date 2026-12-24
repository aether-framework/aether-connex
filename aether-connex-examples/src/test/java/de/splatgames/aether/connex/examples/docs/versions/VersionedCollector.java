package de.splatgames.aether.connex.examples.docs.versions;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.LoginListener;

import java.util.function.Consumer;
import java.util.function.Predicate;

/** The server end: agrees on a version, checks the login, and takes readings of both versions. */
public final class VersionedCollector
        implements HelloListener, LoginListener, ReadingListener {

    private final Connection connection;
    private final Predicate<Login> known;
    private final StationVersions versions;
    private final Consumer<Reading> store;
    private boolean decided;

    public VersionedCollector(Connection connection, Predicate<Login> known,
                              StationVersions versions, Consumer<Reading> store) {
        this.connection = connection;
        this.known = known;
        this.versions = versions;
        this.store = store;
    }

    // @start region="agree-version-collector"
    @Override
    public void onHello(Hello hello) {
        if (hello.version() < VersionedProtocol.OLDEST) {
            this.connection.send(new Welcome(0));
            this.connection.close();
            return;
        }
        int version = Math.min(hello.version(), VersionedProtocol.NEWEST);
        this.connection.attributes().set(VersionedProtocol.VERSION, version);
        this.connection.send(new Welcome(version));
        this.connection.enterPhase(VersionedProtocol.LOGIN);
    }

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
        int version = this.connection.attributes().get(VersionedProtocol.VERSION);
        this.versions.seen(login.station(), version);
        this.connection.send(new LoginAccepted(60));
        this.connection.enterPhase(VersionedProtocol.reportingPhase(version));
    }
    // @end

    // @start region="older-version-listener"
    @Override
    public void onReading(Reading reading) {
        this.store.accept(reading);
        this.connection.send(new ReadingStored(reading.number(), 60));
    }
    // @end
}
