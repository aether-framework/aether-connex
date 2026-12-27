@Test
void everyDayComesBackAsItWasSent() {
    CodecProperties.checkAll(HourlyReadings.CODEC, random ->
            new HourlyReadings("roof", random.ints(random.nextInt(25),
                    -900, 701).boxed().toList()));
}
