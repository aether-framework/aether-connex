package de.splatgames.aether.connex.examples.docs.packets;

import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;

/** A protocol with one packet, for both ends. */
// @start region="write-a-packet-and-its-codec-protocol"
public final class WindProtocol {

    public static final PhaseId REPORTING = PhaseId.of("reporting");
    public static final int MAX_FRAME_LENGTH = 1024;

    private WindProtocol() {
    }

    public static Protocol create() {
        return new PacketRegistry()
                .declarePhase(REPORTING)
                .declareInitialPhase(REPORTING)
                .register(REPORTING, PacketDirection.TO_ACCEPTOR, 2,
                        WindReading.class, WindListener.class,
                        WindReading.CODEC)
                .build();
    }
}
// @end
