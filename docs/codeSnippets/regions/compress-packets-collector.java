record ReportCollector(Connection connection, CompressionHandler compression,
                       Predicate<Login> known, Consumer<Report> store)
        implements LoginListener, ReportListener {

    @Override
    public void onLogin(Login login) {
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
