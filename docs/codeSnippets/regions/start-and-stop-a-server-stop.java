@Override
public void close() {
    List<Connection> last = List.copyOf(this.open);
    CountDownLatch ended = new CountDownLatch(last.size());
    last.forEach(each -> each.onClose(gone -> ended.countDown()));
    this.server.close();
    try {
        ended.await(5, TimeUnit.SECONDS);
    } catch (InterruptedException stop) {
        Thread.currentThread().interrupt();
    }
}
