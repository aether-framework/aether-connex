@Test
void theLargestBatchFitsIntoAFrame() {
    ReadingBatch largest = new ReadingBatch(Collections.nCopies(
            ReadingBatch.MAX_READINGS, new Reading(2_097_151, -1_048_576)));
    ByteBuf bytes = Unpooled.buffer();
    largest.write(PacketBuffer.wrapping(bytes));
    int packetId = 1;
    assertThat(packetId + bytes.readableBytes())
            .isLessThanOrEqualTo(StationProtocol.MAX_FRAME_LENGTH);
}
