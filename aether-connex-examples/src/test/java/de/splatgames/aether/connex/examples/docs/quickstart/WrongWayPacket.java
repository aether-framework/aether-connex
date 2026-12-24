package de.splatgames.aether.connex.examples.docs.quickstart;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import java.net.InetSocketAddress;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** {@link FirstPacket} with the one line that the quickstart adds. */
public class WrongWayPacket {
    interface CollectorListener extends PacketListener {
        void onHello(Hello hello);
    }
    interface StationListener extends PacketListener {
        void onWelcome(Welcome welcome);
    }

    record Hello(String station) implements Packet<CollectorListener> {
        static final Codec<Hello> CODEC =
                Codec.decoding(Hello.class, in -> new Hello(in.readString(64)));
        @Override public void write(PacketBuffer out) {
            out.writeString(station);
        }
        @Override public void handle(CollectorListener listener) {
            listener.onHello(this);
        }
    }

    record Welcome(String text) implements Packet<StationListener> {
        static final Codec<Welcome> CODEC =
                Codec.decoding(Welcome.class, in -> new Welcome(in.readString(256)));
        @Override public void write(PacketBuffer out) {
            out.writeString(text);
        }
        @Override public void handle(StationListener listener) {
            listener.onWelcome(this);
        }
    }

    public static void main(String[] args) throws Exception {
        PhaseId login = PhaseId.of("login");
        Protocol protocol = new PacketRegistry()
                .declarePhase(login)
                .declareInitialPhase(login)
                .register(login, PacketDirection.TO_ACCEPTOR, 0,
                        Hello.class, CollectorListener.class, Hello.CODEC)
                .register(login, PacketDirection.TO_INITIATOR, 0,
                        Welcome.class, StationListener.class, Welcome.CODEC)
                .build();
        try (Connex.Server server = Connex.server(protocol,
                new InetSocketAddress("localhost", 0), 1024,
                (phase, station) -> (CollectorListener) hello ->
                        station.send(new Welcome("Welcome, " + hello.station())))) {
            var answer = new CompletableFuture<String>();
            Connection collector = Connex.client(
                    protocol, server.localAddress(), 1024,
                    (phase, self) -> (StationListener) welcome ->
                            answer.complete(welcome.text()));
            collector.onClose(ended -> answer.complete("Closed without an answer"));
            // @start region="quickstart-wrong-way"
            collector.send(new Welcome("sent by the station"));
            collector.send(new Hello("north-pier"));
            // @end
            System.out.println(answer.get(5, TimeUnit.SECONDS));
            collector.close();
        }
    }
}
