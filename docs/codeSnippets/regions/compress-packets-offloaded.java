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
