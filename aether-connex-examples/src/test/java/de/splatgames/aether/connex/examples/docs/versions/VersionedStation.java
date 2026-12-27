package de.splatgames.aether.connex.examples.docs.versions;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.LoginAnswerListener;

import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/** The client end: says which version it speaks, logs in, and enters the phase of the agreed version. */
public final class VersionedStation
        implements WelcomeListener, LoginAnswerListener, ReadingAnswerListener {

    private final Connection connection;
    private final Login login;
    private final CompletableFuture<Integer> ready;
    private final Consumer<ReadingStored> stored;

    public VersionedStation(Connection connection, Login login,
                            CompletableFuture<Integer> ready,
                            Consumer<ReadingStored> stored) {
        this.connection = connection;
        this.login = login;
        this.ready = ready;
        this.stored = stored;
    }

    // @start region="agree-version-station"
    @Override
    public void onWelcome(Welcome welcome) {
        int version = welcome.version();
        if (version < VersionedProtocol.OLDEST
                || version > VersionedProtocol.NEWEST) {
            this.ready.completeExceptionally(
                    new IOException("No common version, update this station"));
            this.connection.close();
            return;
        }
        this.connection.attributes().set(VersionedProtocol.VERSION, version);
        this.connection.enterPhase(VersionedProtocol.LOGIN);
        this.connection.send(this.login);
    }

    @Override
    public void onLoginAccepted(LoginAccepted answer) {
        int version = this.connection.attributes().get(VersionedProtocol.VERSION);
        this.connection.enterPhase(VersionedProtocol.reportingPhase(version));
        this.ready.complete(version);
    }
    // @end

    @Override
    public void onReadingStored(ReadingStored answer) {
        this.stored.accept(answer);
    }
}
