@Test
void bothHalvesOfTheCodecMatch() {
    CodecProperties.checkAll(WindReading.CODEC, random ->
            new WindReading(random.nextInt(2_000_000),
                    random.nextInt(1_000), "mast-" + random.nextInt(100)));
}
