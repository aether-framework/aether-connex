@Override
public void onStillHere(StillHere sign) {
    this.heartbeat.heard(this.connection);
}
