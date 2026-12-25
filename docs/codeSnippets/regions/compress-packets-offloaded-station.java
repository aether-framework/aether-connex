@Override
public void onLoginAccepted(LoginAccepted answer) {
    this.compression.begin();
    this.connection.enterPhase(ReportProtocol.REPORTS);
    this.connection.send(new Report(this.text));
}
