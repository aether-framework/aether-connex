package de.splatgames.aether.connex.examples.docs.diagnose;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.examples.docs.station.Collector;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;
import de.splatgames.aether.connex.transport.Transports;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;

class DescribeTest {

    // @start region="print-a-protocol-test"
    @Test
    void theTableIsTheOneInTheFile() throws IOException {
        assertThat(StationProtocol.create().describe() + "\n")
                .isEqualTo(Output.of("station-table.txt"));
    }
    // @end

    @Test
    void aConnectionSaysWhereItIs() throws IOException {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final ConnexChannel connex = ConnexChannel.forProtocol(StationProtocol.create(),
                PacketDirection.TO_ACCEPTOR, StationProtocol.MAX_FRAME_LENGTH);
        final Connection connection = connex.install(channel,
                (phase, installing) -> new Collector(installing, login -> true, reading -> { }));
        assertThat(connection + "\n").isEqualTo(Output.of("connection-line.txt"));
        assertThat(ConnexChannel.describe(connection) + "\n").isEqualTo(Output.of("connection.txt"));
        channel.finishAndReleaseAll();
    }

    @Test
    void theTransportsNameTheOneInUse() {
        assertThat(Transports.describe()).contains("nio (preference ").contains("* ");
    }
}
