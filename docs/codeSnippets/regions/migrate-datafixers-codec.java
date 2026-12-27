public final class OlderReadings {

    static final TypeReference READING = new TypeReference("reading");

    static final DatafixersMigrator MIGRATOR = new DatafixersMigrator(
            new DataFixerBuilder(new DataVersion(2))
                    .addFix(READING, new ReadingGetsItsSensor())
                    .build(),
            READING, new DataVersion(1), new DataVersion(2));

    public static final Codec<Reading> VERSION_1 =
            Codec.decoding(Reading.class, OlderReadings::read);

    private OlderReadings() {
    }
