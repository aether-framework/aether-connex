public record HourlyReadings(String sensor, List<Integer> tenths)
        implements Packet<HourlyReadingsListener> {

    static final int MAX_SENSOR_BYTES = 32;
    static final int MAX_HOURS = 24;
    static final DiagnosticCode IMPOSSIBLE_TEMPERATURE =
            new DiagnosticCode(9001);

    public static final Codec<HourlyReadings> CODEC =
            Codec.decoding(HourlyReadings.class, HourlyReadings::read);

    public HourlyReadings {
        tenths = List.copyOf(tenths);
        if (tenths.size() > MAX_HOURS) {
            throw new IllegalArgumentException("A day has 24 hours");
        }
        if (!tenths.stream().allMatch(HourlyReadings::isPossible)) {
            throw new IllegalArgumentException("No temperature: " + tenths);
        }
    }

    private static boolean isPossible(int tenths) {
        return tenths >= -900 && tenths <= 700;
    }
