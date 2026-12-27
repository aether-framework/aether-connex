CountDownLatch ended = new CountDownLatch(1);
connection.onClose(gone -> {
    System.out.println("Connection ended");
    ended.countDown();
});
connection.close();
if (!ended.await(5, TimeUnit.SECONDS)) {
    System.out.println("Still open after five seconds");
}
