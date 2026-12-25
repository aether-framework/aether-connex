package de.splatgames.aether.connex.examples.docs.packets;

import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;

/** The two packets of an upload. */
public final class PhotoProtocol {

    public static final PhaseId REPORTING = PhaseId.of("reporting");
    public static final int MAX_FRAME_LENGTH = 1024;

    private PhotoProtocol() {
    }

    // @start region="send-data-larger-than-a-frame-protocol"
    public static Protocol create() {
        return new PacketRegistry()
                .declarePhase(REPORTING)
                .declareInitialPhase(REPORTING)
                .register(REPORTING, PacketDirection.TO_ACCEPTOR, 3,
                        PhotoPart.class, PhotoListener.class, PhotoPart.CODEC)
                .register(REPORTING, PacketDirection.TO_INITIATOR, 3,
                        PartStored.class, PhotoAnswerListener.class,
                        PartStored.CODEC)
                .build();
    }
    // @end
}
