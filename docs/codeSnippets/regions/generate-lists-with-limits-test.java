@Test
void writeAndTheGeneratedCodecAgree() {
    CodecProperties.checkAll(ReadingBatchCodec.codec(),
            random -> new ReadingBatch(
                    random.ints(random.nextInt(61), -500, 500)
                            .boxed().toList(),
                    random.ints(random.nextInt(6), 0, 1000)
                            .mapToObj(n -> "warning " + n).toList()));
}
