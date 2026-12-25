package de.splatgames.aether.connex.examples.docs.reference;

// @start region="station-example-login-accepted"
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.packet.Packet;

public record LoginAccepted(int secondsBetweenReadings)
        implements Packet<LoginAnswerListener> {

    public static final Codec<LoginAccepted> CODEC =
            Codec.decoding(LoginAccepted.class,
                    in -> new LoginAccepted(in.readVarInt()));

    @Override
    public void write(PacketBuffer out) {
        out.writeVarInt(this.secondsBetweenReadings);
    }

    @Override
    public void handle(LoginAnswerListener listener) {
        listener.onLoginAccepted(this);
    }
}
// @end
