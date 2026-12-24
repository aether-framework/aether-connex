public final class Heartbeat implements AutoCloseable {

    private static final ConnectionAttributes.Key<Long> LAST_HEARD =
            ConnectionAttributes.Key.of("last-heard", Long.class);

    private final ScheduledExecutorService timer =
            Executors.newSingleThreadScheduledExecutor();
    private final Duration every;
    private final Duration limit;

    public Heartbeat(Duration every, Duration limit) {
        this.every = every;
        this.limit = limit;
    }
