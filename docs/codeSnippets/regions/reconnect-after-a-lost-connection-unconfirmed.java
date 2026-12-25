public final class UnconfirmedReadings {

    private static final System.Logger LOG =
            System.getLogger(UnconfirmedReadings.class.getName());
    private static final int MAX_KEPT = 1_000;

    private final SequencedMap<Long, NumberedReading> kept =
            new LinkedHashMap<>();
    private final ReadingNumbers numbers;
    private Connection connection;

    public UnconfirmedReadings(ReadingNumbers numbers) {
        this.numbers = numbers;
    }

    public void report(int tenthsOfDegree) throws IOException {
        keepAndSend(new NumberedReading(this.numbers.take(), tenthsOfDegree));
    }
