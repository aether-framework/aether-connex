public record ReadingBatch(
        List<Integer> tenthsOfDegree,
        List<String> warnings)
        implements Packet<StationListener> {

    public ReadingBatch {
        tenthsOfDegree = List.copyOf(tenthsOfDegree);
        warnings = List.copyOf(warnings);
        if (tenthsOfDegree.size() > 60 || warnings.size() > 5) {
            throw new IllegalArgumentException("too much for one packet");
        }
        for (String warning : warnings) {
            if (warning.getBytes(StandardCharsets.UTF_8).length > 100) {
                throw new IllegalArgumentException("warning too long");
            }
        }
    }

    @Override
    public void write(PacketBuffer out) {
        out.writeVarInt(this.tenthsOfDegree.size());
        for (int value : this.tenthsOfDegree) {
            out.writeVarIntZigZag(value);
        }
        out.writeVarInt(this.warnings.size());
        for (String warning : this.warnings) {
            out.writeString(warning);
        }
    }

    @Override
    public void handle(StationListener listener) {
        listener.onBatch(this);
    }
}
