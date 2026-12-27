package de.splatgames.aether.connex.examples.docs.phases;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.packet.Packet;

/** The collector asks the station to stop reporting and to accept service orders. */
public record StartService() implements Packet<StartServiceListener> {

    public static final Codec<StartService> CODEC = Codec.decoding(StartService.class, in -> new StartService());

    @Override
    public void write(final PacketBuffer out) {
        // The id says everything.
    }

    @Override
    public void handle(final StartServiceListener listener) {
        listener.onStartService(this);
    }
}
