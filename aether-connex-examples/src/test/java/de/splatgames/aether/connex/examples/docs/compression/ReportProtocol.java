package de.splatgames.aether.connex.examples.docs.compression;

import com.github.luben.zstd.Zstd;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.LoginAnswerListener;
import de.splatgames.aether.connex.examples.docs.station.LoginListener;

import static de.splatgames.aether.connex.examples.docs.station.StationProtocol.LOGIN;

/** A station that logs in and then sends long reports. */
public final class ReportProtocol {

    public static final PhaseId REPORTS = PhaseId.of("reports");

    // @start region="compress-packets-limits"
    public static final int THRESHOLD = 256;
    public static final int MAX_PACKET_LENGTH = 64 * 1024;
    public static final int MAX_FRAME_LENGTH =
            3 + (int) Zstd.compressBound(MAX_PACKET_LENGTH);
    // @end

    private ReportProtocol() {
    }

    public static Protocol create() {
        return new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(REPORTS)
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, REPORTS)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0,
                        Login.class, LoginListener.class, Login.CODEC)
                .register(LOGIN, PacketDirection.TO_INITIATOR, 0,
                        LoginAccepted.class, LoginAnswerListener.class, LoginAccepted.CODEC)
                .register(REPORTS, PacketDirection.TO_ACCEPTOR, 0,
                        Report.class, ReportListener.class, Report.CODEC)
                .register(REPORTS, PacketDirection.TO_INITIATOR, 0,
                        ReportStored.class, ReportAnswerListener.class, ReportStored.CODEC)
                .build();
    }
}
