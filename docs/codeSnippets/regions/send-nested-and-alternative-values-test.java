@Test
void everyKindOfMeasurementComesBack() {
    CodecProperties.checkAll(Observation.CODEC, random -> new Observation(
            new SensorInfo(random.nextInt(100), "mast",
                    new Position(random.nextInt(), random.nextInt())),
            switch (random.nextInt(3)) {
                case 0 -> new Temperature(random.nextInt(-600, 600));
                case 1 -> new Wind(random.nextInt(900), random.nextInt(360));
                default -> new Outage("cable " + random.nextInt(9));
            }));
}
