package de.splatgames.aether.connex.examples.docs.compression;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.LoginAnswerListener;

import java.util.concurrent.CompletableFuture;

/** The client end: compression begins with the answer to its login. */
// @start region="compress-packets-station"
record ReportStation(Connection connection, CompressionHandler compression,
                     String text, CompletableFuture<ReportStored> stored)
        implements LoginAnswerListener, ReportAnswerListener {

    @Override
    public void onLoginAccepted(LoginAccepted answer) {
        this.compression.begin();
        this.connection.enterPhase(ReportProtocol.REPORTS);
        this.connection.send(new Report(this.text));
    }

    @Override
    public void onReportStored(ReportStored answer) {
        this.stored.complete(answer);
    }
}
// @end
