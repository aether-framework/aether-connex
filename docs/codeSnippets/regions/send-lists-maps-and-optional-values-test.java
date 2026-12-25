@Test
void summariesComeBackAsTheyWere() {
    CodecProperties.checkAll(DailySummary.CODEC, random -> new DailySummary(
            Collections.nCopies(random.nextInt(25),
                    new Reading(random.nextInt(100), random.nextInt(400))),
            random.nextBoolean() ? Map.of() : Map.of(Sensor.WIND, 55),
            random.nextBoolean() ? Optional.empty() : Optional.of("ice")));
}

@Test
void oneReadingTooManyIsNotSent() {
    DailySummary tooLong = new DailySummary(
            Collections.nCopies(25, new Reading(1, 0)),
            Map.of(), Optional.empty());
    PacketBuffer out = PacketBuffer.wrapping(Unpooled.buffer());
    assertThatThrownBy(() -> DailySummary.CODEC.encode(out, tooLong))
            .isInstanceOf(IllegalArgumentException.class);
}
