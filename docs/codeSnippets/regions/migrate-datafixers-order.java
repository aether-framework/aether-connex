static Dynamic<PacketTree> sensorBeforeTenths(Dynamic<PacketTree> reading) {
    Dynamic<PacketTree> tenths = reading.get("tenths");
    return reading.remove("tenths")
            .set("sensor", new Dynamic<>(reading.ops(),
                    new PacketTree.Text("main", 32)))
            .set("tenths", tenths);
}
