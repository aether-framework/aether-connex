/** Counts packets that arrive too early, and keeps the last one. */
public static final class EarlyPackets
        implements UnexpectedPacketPolicy.Callback {

    private final LongAdder count = new LongAdder();
    private volatile PacketContext last;

    @Override
    public void onUnexpectedPacket(PacketContext context) {
        this.count.increment();
        this.last = context;
    }

    public String report() {
        return this.count.sum() + " refused, last: " + this.last;
    }
}
