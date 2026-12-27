class StationCodecsTest {

    @Test
    void theReadingCodecIsConsistent() {
        CodecProperties.checkAll(Reading.CODEC, random -> new Reading(
                random.nextInt(0, 2_097_152),
                random.nextInt(-1_048_576, 1_048_576)));
    }

    @Test
    void theLoginCodecIsConsistent() {
        CodecProperties.checkAll(Login.CODEC, random -> new Login(
                text(random, 64), text(random, 128)));
    }

    /** Printable ASCII, so one character is one byte. */
    private static String text(RandomGenerator random, int maxBytes) {
        return random.ints(random.nextInt(maxBytes + 1), ' ', '~' + 1)
                .collect(StringBuilder::new, StringBuilder::appendCodePoint,
                        StringBuilder::append)
                .toString();
    }
}
