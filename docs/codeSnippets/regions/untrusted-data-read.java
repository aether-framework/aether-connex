private static HourlyReadings read(PacketBuffer in) {
    String sensor = in.readString(MAX_SENSOR_BYTES);
    int count = in.readVarInt();
    if (count > MAX_HOURS) {
        throw new ProtocolViolationException(
                Diagnostics.ELEMENT_COUNT_EXCEEDS_LIMIT,
                count + " readings for one day, and 24 are possible.");
    }
    List<Integer> tenths = new ArrayList<>(count);
    for (int hour = 0; hour < count; hour++) {
        int value = in.readVarIntZigZag();
        if (!isPossible(value)) {
            throw new ProtocolViolationException(IMPOSSIBLE_TEMPERATURE,
                    value + " tenths of a degree are no temperature.");
        }
        tenths.add(value);
    }
    return new HourlyReadings(sensor, tenths);
}
