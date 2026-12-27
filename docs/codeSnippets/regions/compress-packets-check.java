@Test
void aLongReportGetsSmaller() {
    String text = "12:00 -12.5 degrees\n".repeat(200);
    EmbeddedChannel channel = new EmbeddedChannel(new CompressionHandler());
    channel.pipeline().get(CompressionHandler.class).begin();

    channel.writeOutbound(Unpooled.copiedBuffer(text, UTF_8));
    ByteBuf frame = channel.readOutbound();
    assertThat(frame.readableBytes()).isLessThan(100);

    channel.writeInbound(frame);
    ByteBuf packet = channel.readInbound();
    assertThat(packet.toString(UTF_8)).isEqualTo(text);
    packet.release();
    channel.finishAndReleaseAll();
}
