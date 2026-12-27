@Test
void writeAndTheGeneratedCodecAgree() {
    CodecProperties.checkAll(StationStatusCodec.codec(),
            random -> new StationStatus(
                    random.nextInt(100_000),
                    random.nextInt(100_000),
                    random.nextBoolean(),
                    Power.values()[random.nextInt(3)],
                    "remark " + random.nextInt(1000)));
}
