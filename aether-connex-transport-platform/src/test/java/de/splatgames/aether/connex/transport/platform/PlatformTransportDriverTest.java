package de.splatgames.aether.connex.transport.platform;

import de.splatgames.aether.connex.transport.TransportDriver;
import de.splatgames.aether.connex.transport.Transports;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

// This artifact's whole contribution is three service entries. A driver that is written and not
// registered is a driver nothing loads, and the failure is silent: the framework selects the
// portable transport and the application is simply slower than it was meant to be. So what is
// asserted here is discovery through the same ServiceLoader production uses, not construction.
class PlatformTransportDriverTest {

    @Test
    void allThreeDriversAreDiscoveredWhenThisArtifactIsOnTheClassPath() {
        assertThat(Transports.discovered())
                .extracting(TransportDriver::name)
                .as("registered in META-INF/services, loaded the way Transports loads them in "
                        + "production; a driver missing from that file is a driver that silently "
                        + "never runs")
                .contains(EpollTransportDriver.NAME, IoUringTransportDriver.NAME,
                        KQueueTransportDriver.NAME);
    }

    @Test
    void theNativeDriversAreAllPreferredOverThePortableOne() {
        final List<TransportDriver> discovered = Transports.discovered();

        assertThat(discovered.getLast().name())
                .as("the portable transport is the floor: it is what runs when nothing native can, "
                        + "and it must never be walked to while something native is available")
                .isEqualTo("nio");
        assertThat(discovered.getFirst().name())
                .as("io_uring is preferred where a kernel can run it, which is what the module "
                        + "documentation states and what this holds it to")
                .isEqualTo(IoUringTransportDriver.NAME);
    }

    @Test
    void epollAndKqueueAskEquallyBecauseNoMachineOffersBoth() {
        assertThat(new EpollTransportDriver().preference())
                .as("Linux has one and the BSDs have the other, so a number that ranked them "
                        + "against each other would be ranking two things that never compete")
                .isEqualTo(new KQueueTransportDriver().preference());
    }

    @Test
    void everyDriverAnswersWithChannelTypesFromItsOwnTransport() {
        for (final TransportDriver driver : Transports.discovered()) {
            final String server = driver.serverChannelType().getName();
            final String client = driver.clientChannelType().getName();
            assertThat(server)
                    .as(driver.name() + " must not hand back a channel from a different transport: "
                            + "Netty refuses one its event loop cannot drive, and it refuses it at "
                            + "bind rather than at construction, so a mismatch here surfaces as a "
                            + "failure to start rather than as a wrong type")
                    .isEqualTo(client.replace("SocketChannel", "ServerSocketChannel"));
            assertThat(client.substring(0, client.lastIndexOf('.')))
                    .as(driver.name() + "'s two channel types come from one package")
                    .isEqualTo(server.substring(0, server.lastIndexOf('.')));
        }
    }

    @Test
    void aDriverThatCannotRunSaysSoRatherThanThrowingWhenAsked() {
        for (final TransportDriver driver : Transports.discovered()) {
            // Asking is the operation the selection performs on every driver on every start-up,
            // including the ones that cannot run here. A driver that threw instead of answering
            // would take down an application that never asked for it.
            final boolean available = driver.isAvailable();
            final Throwable cause = driver.unavailabilityCause();
            if (available) {
                continue;
            }
            assertThat(cause)
                    .as(driver.name() + " is unavailable, and a native transport always knows why: "
                            + "a missing binary, a kernel that is too old, or a limit too low. "
                            + "Netty holds that cause and this driver passes it on rather than "
                            + "reducing it to a boolean")
                    .isNotNull();
        }
    }

    @Test
    void whateverIsSelectedCanActuallyRun() {
        assertThat(Transports.select().isAvailable())
                .as("the one thing selection promises, asserted on this machine's real answer "
                        + "rather than on a fake driver's")
                .isTrue();
    }
}
