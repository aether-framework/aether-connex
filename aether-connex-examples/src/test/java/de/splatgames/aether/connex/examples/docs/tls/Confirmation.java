package de.splatgames.aether.connex.examples.docs.tls;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.crypto.TranscriptBinding;

/** What one end derived from the TLS session and from the packets before it. */
public record Confirmation(byte[] value) implements Packet<ConfirmationListener> {

    public static final Codec<Confirmation> CODEC = Codec.decoding(Confirmation.class,
            in -> new Confirmation(
                    in.readByteArray(TranscriptBinding.CONFIRMATION_LENGTH)));

    @Override
    public void write(PacketBuffer out) {
        out.writeByteArray(this.value);
    }

    @Override
    public void handle(ConfirmationListener listener) {
        listener.onConfirmation(this);
    }
}
