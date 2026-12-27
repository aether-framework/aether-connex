package de.splatgames.aether.connex.examples.docs.packets;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.packet.Packet;

import java.nio.charset.StandardCharsets;

/** A text from the collector to the station, with a signature over it. */
// @start region="send-text-bytes-and-enums-packet"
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
    // @end

    // @start region="send-text-bytes-and-enums-check"
    public Notice {
        if (text.getBytes(StandardCharsets.UTF_8).length > MAX_TEXT_BYTES) {
            throw new IllegalArgumentException("text: at most 200 bytes");
        }
        if (signature.length > MAX_SIGNATURE_BYTES) {
            throw new IllegalArgumentException("signature: at most 64 bytes");
        }
    }
    // @end

    @Override
    public void handle(NoticeListener listener) {
        listener.onNotice(this);
    }
}
