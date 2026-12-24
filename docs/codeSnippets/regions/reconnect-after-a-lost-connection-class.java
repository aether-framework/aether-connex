public final class StationLink implements AutoCloseable {

    private static final System.Logger LOG =
            System.getLogger(StationLink.class.getName());

    private final ScheduledThreadPoolExecutor worker =
            new ScheduledThreadPoolExecutor(1,
                    new ThreadPoolExecutor.DiscardPolicy());
    private final AtomicInteger failures = new AtomicInteger();
    private final Protocol protocol = StationProtocol.create();
    private final String host;
    private final int port;
    private final Login login;
    private final UnconfirmedReadings readings;
    private Connection connection;
    private boolean closed;

    public StationLink(String host, int port, Login login,
                       UnconfirmedReadings readings) {
        this.host = host;
        this.port = port;
        this.login = login;
        this.readings = readings;
        this.worker.execute(this::connect);
    }
