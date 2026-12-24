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
