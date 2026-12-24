package de.splatgames.aether.connex.examples.docs.station;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.packet.Packet;

/** The first packet of a station: who it is, and the token that proves it. */
// @start region="station-login"
public record Login(String station, String token)
        implements Packet<LoginListener> {

    public static final Codec<Login> CODEC = Codec.decoding(Login.class,
            in -> new Login(in.readString(64), in.readString(128)));

    @Override
    public void write(PacketBuffer out) {
        out.writeString(this.station);
        out.writeString(this.token);
    }

    @Override
    public void handle(LoginListener listener) {
        listener.onLogin(this);
    }
}
// @end
