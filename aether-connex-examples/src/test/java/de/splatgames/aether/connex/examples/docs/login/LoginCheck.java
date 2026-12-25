package de.splatgames.aether.connex.examples.docs.login;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.connection.ConnectionAttributes;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.LoginListener;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;

import java.util.function.Predicate;

/** The collector during {@code login}: one attempt for each connection. */
// @start region="let-only-known-peers-in-check"
public final class LoginCheck implements LoginListener {

    public static final ConnectionAttributes.Key<String> STATION =
            ConnectionAttributes.Key.of("station", String.class);

    private final Connection connection;
    private final Predicate<Login> known;
    private boolean decided;

    public LoginCheck(Connection connection, Predicate<Login> known) {
        this.connection = connection;
        this.known = known;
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
        this.connection.attributes().set(STATION, login.station());
        this.connection.send(new LoginAccepted(60));
        this.connection.enterPhase(StationProtocol.REPORTING);
    }
}
// @end
