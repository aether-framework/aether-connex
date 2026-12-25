package de.splatgames.aether.connex.examples.docs.phases;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.packet.Packet;

/** The last packet of the station in {@code reporting}. */
public record ServiceReady() implements Packet<ServiceReadyListener> {

    public static final Codec<ServiceReady> CODEC = Codec.decoding(ServiceReady.class, in -> new ServiceReady());

    @Override
    public void write(final PacketBuffer out) {
        // The id says everything.
    }

    @Override
    public void handle(final ServiceReadyListener listener) {
        listener.onServiceReady(this);
    }
}
