@Override
public void onStartService(StartService packet) {
    this.connection.send(new ServiceReady());
    this.connection.enterPhase(ServiceProtocol.SERVICE);
}
