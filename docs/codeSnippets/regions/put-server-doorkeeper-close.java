@Override
public void close() {
    this.timer.shutdownNow();
}
