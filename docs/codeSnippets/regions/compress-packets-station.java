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
