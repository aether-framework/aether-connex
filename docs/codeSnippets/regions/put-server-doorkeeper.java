public final class Doorkeeper implements ListenerFactory, AutoCloseable {

    private static final ConnectionAttributes.Key<Boolean> SEEN =
            ConnectionAttributes.Key.of("seen", Boolean.class);

    private final ScheduledThreadPoolExecutor timer =
            new ScheduledThreadPoolExecutor(1);
    private final ConnectionLimits limits;
    private final Duration loginTime;
    private final Set<PhaseId> afterLogin;
    private final ListenerFactory listeners;

    public Doorkeeper(ConnectionLimits limits, Duration loginTime,
                      Set<PhaseId> afterLogin, ListenerFactory listeners) {
        this.limits = limits;
        this.loginTime = loginTime;
        this.afterLogin = Set.copyOf(afterLogin);
        this.listeners = listeners;
        this.timer.setRemoveOnCancelPolicy(true);
    }
