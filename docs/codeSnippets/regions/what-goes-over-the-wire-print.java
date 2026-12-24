static String bodyOf(Reading reading) {
    ByteBuf bytes = Unpooled.buffer();
    Reading.CODEC.encode(PacketBuffer.wrapping(bytes), reading);
    return ByteBufUtil.hexDump(bytes);
}
