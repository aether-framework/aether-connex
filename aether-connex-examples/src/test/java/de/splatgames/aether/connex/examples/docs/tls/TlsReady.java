package de.splatgames.aether.connex.examples.docs.tls;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.packet.Packet;

/** The last packet in the clear: the next bytes of both ends are TLS. */
public record TlsReady() implements Packet<TlsReadyListener> {

    public static final Codec<TlsReady> CODEC = Codec.decoding(TlsReady.class,
            in -> new TlsReady());

    @Override
    public void write(PacketBuffer out) {
    }

    @Override
    public void handle(TlsReadyListener listener) {
        listener.onTlsReady(this);
    }
}
