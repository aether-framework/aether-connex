public final class PendingReadings {

    private static final int MAX_PENDING = 100;
    private static final int NUMBERS = 2_097_152;

    private final Map<Integer, CompletableFuture<ReadingStored>> pending =
            new HashMap<>();
    private final Duration limit;
    private int next;
    private boolean closed;

    public PendingReadings(Duration limit) {
        this.limit = limit;
    }
