@Test
void aNameOf65BytesIsRefusedWithItsCode() {
    ByteBuf bytes = Unpooled.buffer();
    try {
        PacketBuffer buffer = PacketBuffer.wrapping(bytes);
        new Login("x".repeat(65), "secret").write(buffer);

        ProtocolViolationException refusal = assertThrows(
                ProtocolViolationException.class,
                () -> Login.CODEC.decode(buffer));
        assertEquals("AC2003", refusal.code().id());
    } finally {
        bytes.release();
    }
}
