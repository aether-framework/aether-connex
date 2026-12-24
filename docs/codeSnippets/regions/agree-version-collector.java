@Override
public void onHello(Hello hello) {
    if (hello.version() < VersionedProtocol.OLDEST) {
        this.connection.send(new Welcome(0));
        this.connection.close();
        return;
    }
    int version = Math.min(hello.version(), VersionedProtocol.NEWEST);
    this.connection.attributes().set(VersionedProtocol.VERSION, version);
    this.connection.send(new Welcome(version));
    this.connection.enterPhase(VersionedProtocol.LOGIN);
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
    int version = this.connection.attributes().get(VersionedProtocol.VERSION);
    this.versions.seen(login.station(), version);
    this.connection.send(new LoginAccepted(60));
    this.connection.enterPhase(VersionedProtocol.reportingPhase(version));
}
