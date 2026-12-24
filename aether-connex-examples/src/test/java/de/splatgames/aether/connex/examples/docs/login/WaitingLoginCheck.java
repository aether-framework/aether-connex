package de.splatgames.aether.connex.examples.docs.login;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.LoginListener;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;

import java.util.function.Predicate;

/** The collector during an offloaded {@code login}: the look-up can wait. */
public final class WaitingLoginCheck implements LoginListener {

    private final Connection connection;
    private final Predicate<Login> lookUp;
    private boolean decided;

    /**
     * Creates the listener of one connection.
     *
     * @param connection the connection of the station
     * @param lookUp     tells whether the station is known, and can block
     */
    public WaitingLoginCheck(final Connection connection, final Predicate<Login> lookUp) {
        this.connection = connection;
        this.lookUp = lookUp;
    }

    // @start region="let-only-known-peers-in-waiting"
    @Override
    public void onLogin(Login login) {
        if (this.decided) {
            return;
        }
        this.decided = true;
        if (!this.lookUp.test(login)) {
            this.connection.close();
            return;
        }
        this.connection.attributes()
                .set(LoginCheck.STATION, login.station());
        this.connection.send(new LoginAccepted(60));
        this.connection.requestPhase(StationProtocol.REPORTING);
    }
    // @end
}
