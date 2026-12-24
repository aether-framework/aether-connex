package de.splatgames.aether.connex.examples.docs.tutorial.part2;

// @start region="tutorial-2-login"
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.packet.Packet;

public record Login(String station, String token)
        implements Packet<LoginListener> {

    public static final Codec<Login> CODEC = Codec.decoding(Login.class,
            in -> new Login(in.readString(64), in.readString(128)));

    @Override
    public void write(PacketBuffer out) {
        out.writeString(station);
        out.writeString(token);
    }

    @Override
    public void handle(LoginListener listener) {
        listener.onLogin(this);
    }
}
// @end
