public record Notice(Severity severity, String text, byte[] signature)
        implements Packet<NoticeListener> {

    public static final int MAX_TEXT_BYTES = 200;
    public static final int MAX_SIGNATURE_BYTES = 64;

    public static final Codec<Notice> CODEC = Codec.decoding(Notice.class,
            in -> new Notice(in.readEnum(Severity.class),
                    in.readString(MAX_TEXT_BYTES),
                    in.readByteArray(MAX_SIGNATURE_BYTES)));

    @Override
    public void write(PacketBuffer out) {
        out.writeEnum(this.severity);
        out.writeString(this.text);
        out.writeByteArray(this.signature);
    }
