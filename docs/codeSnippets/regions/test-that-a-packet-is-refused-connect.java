class RefusedPacketTest extends EmbeddedProtocolTest {

    private final List<Login> logins = new CopyOnWriteArrayList<>();
    private final List<Reading> stored = new CopyOnWriteArrayList<>();
    private final CompletableFuture<Void> closed = new CompletableFuture<>();
    private final CompletableFuture<LoginAccepted> ready =
            new CompletableFuture<>();

    private void connectStation() {
        connect(StationProtocol.create(),
                (phase, connection) -> new Collector(connection,
                        this::isKnown, this.stored::add),
                (phase, connection) -> new Station(connection,
                        this.ready, answer -> { }),
                StationProtocol.MAX_FRAME_LENGTH);
        acceptorSide().onClose(ended -> this.closed.complete(null));
    }

    private boolean isKnown(Login login) {
        this.logins.add(login);
        return login.token().equals("secret");
    }
