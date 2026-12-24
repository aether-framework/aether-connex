public final class ReadingGetsItsSensor implements DataFix<PacketTree> {

    @Override
    public String name() {
        return "reading_gets_its_sensor";
    }

    @Override
    public DataVersion fromVersion() {
        return new DataVersion(1);
    }

    @Override
    public DataVersion toVersion() {
        return new DataVersion(2);
    }

    @Override
    public Dynamic<PacketTree> apply(TypeReference type,
                                     Dynamic<PacketTree> reading,
                                     DataFixerContext context) {
        return reading.set("sensor", new Dynamic<>(reading.ops(),
                new PacketTree.Text("main", 32)));
    }
}
