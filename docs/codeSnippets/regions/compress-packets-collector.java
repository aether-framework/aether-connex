final class ReportCollector
        implements LoginListener, ReportListener {

    private final Connection connection;
    private final CompressionHandler compression;
    private final Predicate<Login> known;
    private final Consumer<Report> store;
    private boolean decided;

    ReportCollector(Connection connection, CompressionHandler compression,
                    Predicate<Login> known, Consumer<Report> store) {
        this.connection = connection;
        this.compression = compression;
        this.known = known;
        this.store = store;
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
        this.compression.beginAfter(() ->
                this.connection.send(new LoginAccepted(60)));
        this.connection.enterPhase(ReportProtocol.REPORTS);
    }

    @Override
    public void onReport(Report report) {
        this.store.accept(report);
        this.connection.send(new ReportStored(report.text().length()));
    }
}
