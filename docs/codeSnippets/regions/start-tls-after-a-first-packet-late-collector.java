record GreetingCollector(Connection connection, TlsSwitch encryption,
                         Predicate<Login> known)
        implements StartTlsListener, ConfirmationListener, LoginListener {

    @Override
    public void onStartTls(StartTls packet) {
        this.connection.send(new TlsReady());
        this.encryption.startTls(this.connection);
    }

    @Override
    public void onConfirmation(Confirmation packet) {
        var binding = this.encryption.binding(this.connection);
        binding.verify(packet.value());
        this.connection.send(new Confirmation(binding.confirmation()));
        this.connection.enterPhase(StationProtocol.LOGIN);
    }

    @Override
    public void onLogin(Login login) {
        if (!this.known.test(login)) {
            this.connection.close();
            return;
        }
        this.encryption.loggedIn();
        this.connection.send(new LoginAccepted(60));
    }
}
