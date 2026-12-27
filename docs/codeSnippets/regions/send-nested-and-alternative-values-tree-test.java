@Test
void aTreeThatIsTooDeepIsRefused() {
    assertThat(SensorGroup.CODEC.decode(tree(32)).name())
            .isEqualTo("group");
    assertThat(catchThrowableOfType(ProtocolViolationException.class,
            () -> SensorGroup.CODEC.decode(tree(33))).code().id())
            .isEqualTo("AC2012");
}

private static PacketBuffer tree(int levels) {
    SensorGroup group = new SensorGroup("group", List.of());
    for (int level = 1; level < levels; level++) {
        group = new SensorGroup("group", List.of(group));
    }
    PacketBuffer bytes = PacketBuffer.wrapping(Unpooled.buffer());
    group.write(bytes);
    return bytes;
}
