package de.splatgames.aether.connex.examples.docs.compression;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.LoginAnswerListener;

import java.util.concurrent.CompletableFuture;

/** The client end of an offloaded login: its listener runs off the event loop too, because both use one table. */
record WaitingStation(Connection connection, CompressionHandler compression, String text,
                      CompletableFuture<ReportStored> stored) implements LoginAnswerListener, ReportAnswerListener {

    // @start region="compress-packets-offloaded-station"
    @Override
    public void onLoginAccepted(LoginAccepted answer) {
        this.compression.begin();
        this.connection.requestPhase(ReportProtocol.REPORTS);
        this.connection.send(new Report(this.text));
    }
    // @end

    @Override
    public void onReportStored(final ReportStored answer) {
        this.stored.complete(answer);
    }
}
