public final class ReadingMigrator extends PacketMigrator<PacketTree> {

    @Override
    protected boolean supportsDirection(MigrationDirection direction) {
        return true;
    }

    @Override
    protected PacketTree migrateSupported(PacketTree reading,
                                          MigrationDirection direction) {
        List<NamedField> fields =
                new ArrayList<>(((PacketTree.Fields) reading).fields());
        switch (direction) {
            case FORWARD -> fields.add(new NamedField("sensor",
                    new PacketTree.Text("main", Reading.MAX_SENSOR_BYTES)));
            case BACKWARD -> fields.removeIf(
                    field -> field.name().equals("sensor"));
        }
        return new PacketTree.Fields(fields);
    }
}
