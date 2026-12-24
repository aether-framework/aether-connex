public final class ProxyLine extends ByteToMessageDecoder {

    public static final ConnectionAttributes.Key<InetAddress> STATION_ADDRESS =
            ConnectionAttributes.Key.of("station-address", InetAddress.class);
    private static final int MAX_LINE_BYTES = 107;

    private final ConnexChannel connex;
    private final ListenerFactory listeners;

    public ProxyLine(ConnexChannel connex, ListenerFactory listeners) {
        this.connex = connex;
        this.listeners = listeners;
    }
