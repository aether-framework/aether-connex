public final class Doorkeeper implements ListenerFactory, AutoCloseable {

    private final ScheduledExecutorService timer =
            Executors.newSingleThreadScheduledExecutor();
    private final ConnectionLimits limits;
    private final Duration loginTime;
    private final ListenerFactory listeners;

    public Doorkeeper(ConnectionLimits limits, Duration loginTime,
                      ListenerFactory listeners) {
        this.limits = limits;
        this.loginTime = loginTime;
        this.listeners = listeners;
    }
