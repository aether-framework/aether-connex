@Override
public void onWelcome(Welcome welcome) {
    int version = welcome.version();
    if (version < VersionedProtocol.OLDEST
            || version > VersionedProtocol.NEWEST) {
        this.ready.completeExceptionally(
                new IOException("No common version, update this station"));
        this.connection.close();
        return;
    }
    this.connection.attributes().set(VersionedProtocol.VERSION, version);
    this.connection.enterPhase(VersionedProtocol.LOGIN);
    this.connection.send(this.login);
}

@Override
public void onLoginAccepted(LoginAccepted answer) {
    int version = this.connection.attributes().get(VersionedProtocol.VERSION);
    this.connection.enterPhase(VersionedProtocol.reportingPhase(version));
    this.ready.complete(version);
}
