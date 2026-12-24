package de.splatgames.aether.connex.examples.docs.compression;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.LoginListener;

import java.util.function.Consumer;

/** The server end: compression begins behind its answer to the login. */
// @start region="compress-packets-collector"
record ReportCollector(Connection connection, CompressionHandler compression,
                       Consumer<Report> store)
        implements LoginListener, ReportListener {

    @Override
    public void onLogin(Login login) {
        if (!login.equals(new Login("north-pier", "secret"))) {
            this.connection.close();
            return;
        }
        this.connection.send(new LoginAccepted(60));
        this.compression.begin();
        this.connection.enterPhase(ReportProtocol.REPORTS);
    }

    @Override
    public void onReport(Report report) {
        this.store.accept(report);
        this.connection.send(new ReportStored(report.text().length()));
    }
}
// @end
