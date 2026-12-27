package de.splatgames.aether.connex.examples.docs.phases;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.api.protocol.UnexpectedPacketPolicy;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

/** A peer that writes its bytes by hand, for what a station with the right table cannot send. */
class WirePolicyTest {

    private static final InetSocketAddress ANY_PORT =
            new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);

    /** Length, id 0, and the texts "a" and "secret", each behind its length. */
    private static final byte[] LOGIN = {10, 0, 1, 'a', 6, 's', 'e', 'c', 'r', 'e', 't'};

    private static final byte[] LOGIN_AND_ONE_BYTE = {11, 0, 1, 'a', 6, 's', 'e', 'c', 'r', 'e', 't', 0};

    private static final byte[] READING = {3, 1, 1, 2};

    private static final byte[] READING_AND_ONE_BYTE = {4, 1, 1, 2, 0};

    private static final byte[] UNKNOWN = {1, 9};

    private final Queue<String> collector = new ConcurrentLinkedQueue<>();

    @Test
    void theCollectorTakesEachPacketOnlyInItsPhase() throws Exception {
        assertThat(isClosedAfter(UnexpectedPacketPolicy.close(), LOGIN)).isFalse();
        assertThat(isClosedAfter(UnexpectedPacketPolicy.close(), LOGIN, READING)).isFalse();
        assertThat(this.collector).containsExactly("a is logged in", "a is logged in", "Reading 1: 0.1 degrees");
        this.collector.clear();
        assertThat(isClosedAfter(UnexpectedPacketPolicy.close(), READING)).isTrue();
        assertThat(isClosedAfter(UnexpectedPacketPolicy.close(), UNKNOWN)).isTrue();
        assertThat(this.collector).isEmpty();
        assertThat(isClosedAfter(UnexpectedPacketPolicy.close(), LOGIN, LOGIN)).isTrue();
        assertThat(isClosedAfter(UnexpectedPacketPolicy.close(), LOGIN, UNKNOWN)).isTrue();
        assertThat(this.collector).containsExactly("a is logged in", "a is logged in");
    }

    @Test
    void aBrokenPacketClosesUnderEveryPolicy() throws Exception {
        assertThat(isClosedAfter(UnexpectedPacketPolicy.drop(), LOGIN_AND_ONE_BYTE)).isTrue();
        assertThat(isClosedAfter(UnexpectedPacketPolicy.custom(context -> { }), LOGIN_AND_ONE_BYTE)).isTrue();
        assertThat(this.collector).isEmpty();
        assertThat(isClosedAfter(UnexpectedPacketPolicy.close(), LOGIN, READING_AND_ONE_BYTE)).isTrue();
        assertThat(this.collector).containsExactly("a is logged in");
    }

    private boolean isClosedAfter(final UnexpectedPacketPolicy policy, final byte[]... frames)
            throws IOException {
        try (Connex.Server server = Connex.server(LoginPolicies.create(policy), ANY_PORT,
                StationProtocol.MAX_FRAME_LENGTH, PhaseListeners.collector(this.collector::add));
             Socket socket = new Socket()) {
            socket.connect(server.localAddress(), 5_000);
            socket.setSoTimeout(500);
            for (final byte[] frame : frames) {
                socket.getOutputStream().write(frame);
            }
            final InputStream in = socket.getInputStream();
            for (int read = 0; read < 100; read++) {
                if (in.read() < 0) {
                    return true;
                }
            }
            return fail("The collector sent more than its two answers.");
        } catch (final SocketTimeoutException quiet) {
            return false;
        }
    }
}
