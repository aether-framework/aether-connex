@Test
void aDiscardedBufferIsReleased() {
    PauseHandler handler = new PauseHandler();
    EmbeddedChannel channel = new EmbeddedChannel(handler);
    try {
        handler.pause(true);
        ByteBuf bytes = Unpooled.buffer().writeInt(42);

        channel.writeInbound(bytes);

        assertEquals(0, bytes.refCnt());
    } finally {
        channel.finishAndReleaseAll();
    }
}
