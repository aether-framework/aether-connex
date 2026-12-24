record GreetingStation(Connection connection, TlsSwitch encryption,
                       CompletableFuture<LoginAccepted> ready)
        implements TlsReadyListener, ConfirmationListener, LoginAnswerListener {

    @Override
    public void onTlsReady(TlsReady packet) {
        this.encryption.startTls(this.connection);
        this.encryption.tls().handshakeFuture().addListener(handshake -> {
            if (handshake.isSuccess()) {
                this.connection.send(new Confirmation(this.encryption
                        .binding(this.connection).confirmation()));
            }
        });
    }

    @Override
    public void onConfirmation(Confirmation packet) {
        this.encryption.binding(this.connection).verify(packet.value());
        this.connection.enterPhase(StationProtocol.LOGIN);
        this.connection.send(new Login("north-pier", "secret"));
    }

    @Override
    public void onLoginAccepted(LoginAccepted answer) {
        this.encryption.loggedIn();
        this.ready.complete(answer);
    }
}
