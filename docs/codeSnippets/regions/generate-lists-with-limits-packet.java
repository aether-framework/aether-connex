@PacketType(phase = "reporting", direction = PacketDirection.TO_ACCEPTOR)
public record ReadingBatch(
        @Element(maxElements = 60, of = Wire.Encoding.VAR_INT_ZIG_ZAG)
        List<Integer> tenthsOfDegree,
        @Element.Texts(maxElements = 5, maxBytes = 100)
        List<String> warnings)
        implements Packet<ReportingListener> {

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
