@Override
public void onServiceReady(ServiceReady packet) {
    this.connection.enterPhase(ServiceProtocol.SERVICE);
    this.inService.run();
}
