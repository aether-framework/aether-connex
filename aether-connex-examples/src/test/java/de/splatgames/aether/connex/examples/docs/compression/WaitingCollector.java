package de.splatgames.aether.connex.examples.docs.compression;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.protocol.DispatchMode;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseAttributes;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.LoginAnswerListener;
import de.splatgames.aether.connex.examples.docs.station.LoginListener;

import java.util.function.Consumer;
import java.util.function.Predicate;

import static de.splatgames.aether.connex.examples.docs.compression.ReportProtocol.REPORTS;
import static de.splatgames.aether.connex.examples.docs.station.StationProtocol.LOGIN;

/** The server end with a login that asks a database, and therefore runs off the event loop. */
final class WaitingCollector
        implements LoginListener, ReportListener {

    private final Connection connection;
    private final CompressionHandler compression;
    private final Predicate<Login> known;
    private final Consumer<Report> store;
    private boolean decided;

    WaitingCollector(Connection connection, CompressionHandler compression,
                     Predicate<Login> known, Consumer<Report> store) {
        this.connection = connection;
        this.compression = compression;
        this.known = known;
        this.store = store;
    }

    /** The table of the reports with an offloaded login, whose answer has the same id in both phases. */
    // @start region="compress-packets-offloaded-table"
    static Protocol protocol() {
        return new PacketRegistry()
                .declarePhase(LOGIN, PhaseAttributes.defaults()
                        .withDispatchMode(DispatchMode.ORDERED_OFFLOAD))
                .declarePhase(REPORTS)
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, REPORTS)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0,
                        Login.class, LoginListener.class, Login.CODEC)
                .register(LOGIN, PacketDirection.TO_INITIATOR, 0,
                        LoginAccepted.class, LoginAnswerListener.class,
                        LoginAccepted.CODEC)
                .register(REPORTS, PacketDirection.TO_INITIATOR, 0,
                        LoginAccepted.class, LoginAnswerListener.class,
                        LoginAccepted.CODEC)
                .register(REPORTS, PacketDirection.TO_ACCEPTOR, 0,
                        Report.class, ReportListener.class, Report.CODEC)
                .register(REPORTS, PacketDirection.TO_INITIATOR, 1,
                        ReportStored.class, ReportAnswerListener.class,
                        ReportStored.CODEC)
                .build();
    }
    // @end

    // @start region="compress-packets-offloaded"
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
        this.connection.requestPhase(ReportProtocol.REPORTS);
        this.compression.beginAfter(() ->
                this.connection.send(new LoginAccepted(60)));
    }
    // @end

    @Override
    public void onReport(final Report report) {
        this.store.accept(report);
        this.connection.send(new ReportStored(report.text().length()));
    }
}
