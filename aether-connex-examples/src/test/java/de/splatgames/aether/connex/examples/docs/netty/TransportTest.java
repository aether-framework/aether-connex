package de.splatgames.aether.connex.examples.docs.netty;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.examples.docs.station.Collector;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.Station;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;
import de.splatgames.aether.connex.transport.TransportDriver;
import de.splatgames.aether.connex.transport.Transports;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class TransportTest {

    /** Which transports run here depends on the machine, so the names, the preferences and the order are compared. */
    @Test
    void theDescriptionListsTheTransportsOfThePage() throws IOException {
        final String shown;
        try (InputStream file = Objects.requireNonNull(TransportTest.class.getResourceAsStream("describe.txt"))) {
            shown = new String(file.readAllBytes(), StandardCharsets.UTF_8);
        }
        final Function<String, String> nameAndPreference = line -> line.substring(2, line.indexOf(')') + 1);
        assertThat(Transports.describe().lines().filter(line -> !line.contains("nio-ipv4")).map(nameAndPreference))
                .containsExactlyElementsOf(shown.lines().map(nameAndPreference).toList());
    }

    @Test
    void theSelectedTransportIsMarkedInTheDescription() {
        final String selected = Transports.select().name();
        // @start region="use-a-native-transport-describe"
        System.out.println(Transports.describe());
        // @end
        assertThat(Transports.describe().lines()
                .filter(line -> line.contains("* ")))
                .singleElement().asString().contains("* " + selected + " (preference ").endsWith("): available");
        assertThat(Transports.describe()).contains("  nio-ipv4 (preference -1): available");
        assertThat(selected).isNotEqualTo("nio-ipv4");
    }

    @Test
    void aPinnedDriverCarriesAConversation() throws Exception {
        final CompletableFuture<LoginAccepted> ready = new CompletableFuture<>();
        final InetSocketAddress anyPort =
                new InetSocketAddress(Inet4Address.getByAddress(new byte[]{127, 0, 0, 1}), 0);
        final String before = System.getProperty(Transports.PIN_PROPERTY);
        System.setProperty(Transports.PIN_PROPERTY, "nio-ipv4");
        try {
            final TransportDriver selected = Transports.select();
            assertThat(selected).isInstanceOf(Ipv4TransportDriver.class);
            assertThat(Transports.describe()).contains("* nio-ipv4 (preference -1): available");
            try (Connex.Server server = Connex.server(StationProtocol.create(), anyPort,
                    StationProtocol.MAX_FRAME_LENGTH,
                    (phase, connection) -> new Collector(connection, login -> true, reading -> { }))) {
                final Connection station = Connex.client(StationProtocol.create(), server.localAddress(),
                        StationProtocol.MAX_FRAME_LENGTH,
                        (phase, connection) -> new Station(connection, ready, answer -> { }));
                station.send(new Login("north-pier", "secret"));
                assertThat(ready.get(5, TimeUnit.SECONDS)).isEqualTo(new LoginAccepted(60));
                station.close();
            }
            assertThatThrownBy(() -> Connex.server(StationProtocol.create(),
                    new InetSocketAddress(InetAddress.getByName("::1"), 0), StationProtocol.MAX_FRAME_LENGTH,
                    (phase, connection) -> new Collector(connection, login -> true, reading -> { })))
                    .isInstanceOf(Exception.class);
        } finally {
            restore(before);
        }
    }

    @Test
    void aPinnedTransportThatIsNotThereStopsTheStart() {
        final String before = System.getProperty(Transports.PIN_PROPERTY);
        System.setProperty(Transports.PIN_PROPERTY, "carrier-pigeon");
        try {
            assertThatThrownBy(Transports::select).isInstanceOf(IllegalStateException.class)
                    .hasMessageStartingWith("aether.connex.transport pins the carrier-pigeon transport, and no "
                            + "driver of that name is on this class path.");
        } finally {
            restore(before);
        }
    }

    private static void restore(final String before) {
        if (before == null) {
            System.clearProperty(Transports.PIN_PROPERTY);
        } else {
            System.setProperty(Transports.PIN_PROPERTY, before);
        }
    }
}
