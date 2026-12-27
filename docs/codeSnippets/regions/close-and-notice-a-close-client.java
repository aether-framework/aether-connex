AtomicReference<String> reason =
        new AtomicReference<>("no reason received");
CountDownLatch ended = new CountDownLatch(1);
Connection connection = Connex.client(RefusalProtocol.create(),
        collector, StationProtocol.MAX_FRAME_LENGTH, (phase, self) ->
                new ClosingStation(self, reason::set));
connection.onClose(gone -> {
    System.out.println("Connection ended: " + reason.get());
    ended.countDown();
});
connection.send(login);
