@Test
void theBytesOfAReadingStayTheSame() {
    ByteBuf bytes = Unpooled.buffer();
    try {
        new Reading(1, -125).write(PacketBuffer.wrapping(bytes));
        assertEquals("01f901", ByteBufUtil.hexDump(bytes));
    } finally {
        bytes.release();
    }
}
