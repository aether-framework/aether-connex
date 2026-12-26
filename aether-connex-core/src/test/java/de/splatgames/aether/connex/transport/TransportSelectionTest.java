package de.splatgames.aether.connex.transport;

import io.netty.channel.Channel;
import io.netty.channel.IoHandlerFactory;
import io.netty.channel.ServerChannel;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.ServiceLoader;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// The rules are exercised against drivers that do not exist rather than against the machine's own,
// because the machine's own answer changes with the kernel the tests run on. What is on this class
// path is one transport; the order between four of them, and the refusal to quietly replace a
// pinned one, have to hold everywhere.
class TransportSelectionTest {

    private static final Throwable NO_KERNEL_SUPPORT =
            new UnsupportedOperationException("this kernel does not have it");

    @Test
    void theAvailableDriverThatAsksHardestIsChosen() {
        final Fake best = new Fake("best", 300, true, null);
        final Fake middle = new Fake("middle", 200, true, null);
        final Fake floor = new Fake("floor", 0, true, null);

        assertThat(Transports.select(List.of(best, middle, floor), null))
                .as("the list arrives in discovery order, which is preference order, so the first "
                        + "available one is the answer")
                .isSameAs(best);
    }

    @Test
    void aDriverThatCannotRunIsWalkedPastHoweverHardItAsks() {
        final Fake best = new Fake("best", 300, false, NO_KERNEL_SUPPORT);
        final Fake middle = new Fake("middle", 200, true, null);

        assertThat(Transports.select(List.of(best, middle), null))
                .as("preference says which transport is wanted where several could run, and this "
                        + "one cannot run at all; deploying one artifact to two kernels is the "
                        + "whole reason availability is asked here rather than at build time")
                .isSameAs(middle);
    }

    @Test
    void aPinnedNameWinsAgainstAHigherPreference() {
        final Fake best = new Fake("best", 300, true, null);
        final Fake middle = new Fake("middle", 200, true, null);

        assertThat(Transports.select(List.of(best, middle), "middle"))
                .as("an operator who pinned a transport has overruled the order on purpose")
                .isSameAs(middle);
    }

    @Test
    void aPinnedNameIsReadTheWayAnOperatorWouldHaveTypedIt() {
        final Fake driver = new Fake("epoll", 200, true, null);

        assertThat(Transports.select(List.of(driver), "  EPOLL "))
                .as("a system property is typed by a person, and a transport that failed to be "
                        + "found for a capital letter would be debugged as a missing artifact")
                .isSameAs(driver);
    }

    @Test
    void aPinnedTransportThatCannotRunIsRefusedRatherThanReplaced() {
        final Fake pinned = new Fake("pinned", 300, false, NO_KERNEL_SUPPORT);
        final Fake other = new Fake("other", 200, true, null);

        assertThatThrownBy(() -> Transports.select(List.of(pinned, other), "pinned"))
                .as("silently running on something else turns a deployment decision into a "
                        + "performance mystery: the refusal names what was asked for, why it "
                        + "cannot be honored, and what would run instead if the pin were removed")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(Transports.PIN_PROPERTY)
                .hasMessageContaining("pinned")
                .hasMessageContaining("this kernel does not have it")
                .hasMessageContaining("other")
                .hasCause(NO_KERNEL_SUPPORT);
    }

    @Test
    void aPinnedNameNothingAnswersToIsRefusedAndSaysWhatWasFound() {
        final Fake present = new Fake("present", 200, true, null);

        assertThatThrownBy(() -> Transports.select(List.of(present), "absent"))
                .as("a name that matches nothing is a missing artifact rather than a kernel that "
                        + "cannot run something, and the two send an operator to different places")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("absent")
                .hasMessageContaining("present")
                .hasMessageContaining("aether-connex-transport-platform");
    }

    @Test
    void aBlankPinIsNoPinAtAll() {
        final Fake best = new Fake("best", 300, true, null);

        assertThat(Transports.select(List.of(best), "   "))
                .as("an unset property arrives as null and an emptied one as blank; neither is an "
                        + "operator asking for a transport called nothing")
                .isSameAs(best);
    }

    @Test
    void nothingAvailableIsRefusedRatherThanAnsweredWithSomethingThatCannotRun() {
        final Fake broken = new Fake("broken", 200, false, NO_KERNEL_SUPPORT);

        assertThatThrownBy(() -> Transports.select(List.of(broken), null))
                .as("this cannot happen with an intact class path, because core ships a transport "
                        + "that is always available - so reaching it means the class path is "
                        + "missing or shadowing part of this framework, and the refusal says that")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("broken");
    }

    @Test
    void theDriverThisFrameworkGuaranteesIsDiscoveredAndCanAlwaysRun() {
        assertThat(Transports.discovered())
                .as("core registers the portable driver itself, so a class path with nothing but "
                        + "core still selects a transport")
                .extracting(TransportDriver::name)
                .contains(NioTransportDriver.NAME);
        assertThat(Transports.select().isAvailable())
                .as("whatever was selected can run, which is the one thing selection promises")
                .isTrue();
    }

    @Test
    void theDiscoveredDriversAreOrderedByPreferenceAndThenByName() {
        final List<TransportDriver> discovered = Transports.discovered();

        for (int index = 1; index < discovered.size(); index++) {
            final TransportDriver earlier = discovered.get(index - 1);
            final TransportDriver later = discovered.get(index);
            assertThat(earlier.preference())
                    .as("discovery order is selection order, so it has to be sorted before a "
                            + "caller walks it: " + earlier.name() + " before " + later.name())
                    .isGreaterThanOrEqualTo(later.preference());
            if (earlier.preference() == later.preference()) {
                assertThat(earlier.name())
                        .as("two drivers asking equally are ordered by name, so two machines with "
                                + "one class path walk them the same way rather than the way a "
                                + "class loader happened to produce them")
                        .isLessThan(later.name());
            }
        }
    }

    @Test
    void describeNamesEveryDriverAndMarksTheOneThatWasSelected() {
        final String described = Transports.describe();

        assertThat(described.lines().count())
                .as("one line per driver, so the output is what a start-up log wants")
                .isEqualTo(Transports.discovered().size());
        assertThat(described)
                .as("the question a deployment asks is never which transports exist but why it is "
                        + "not on the fast one, so availability is on every line")
                .contains(NioTransportDriver.NAME)
                .contains("available");
        assertThat(described.lines().filter(line -> line.startsWith("* ")).count())
                .as("exactly one driver is marked as the selected one")
                .isEqualTo(1);
    }

    @Test
    void thePortableDriverAnswersWithTypesThatBelongToTheSameTransport() {
        final NioTransportDriver driver = new NioTransportDriver();

        assertThat(driver.serverChannelType()).isEqualTo(NioServerSocketChannel.class);
        assertThat(driver.clientChannelType()).isEqualTo(NioSocketChannel.class);
        assertThat(driver.ioHandlerFactory())
                .as("Netty refuses a channel its event loop cannot drive, and it refuses it at "
                        + "bind rather than at construction, so the three answers are only useful "
                        + "together")
                .isNotNull();
        assertThat(driver.unavailabilityCause())
                .as("nothing can make Java's own non-blocking I/O unavailable")
                .isNull();
    }

    @Test
    void aDriverThatIsDeclaredButCannotBeConstructedIsNamedByDescribe(final @TempDir Path classes)
            throws IOException {
        final String missing = "com.example.transport.MissingDriver";
        final Path services = classes.resolve("META-INF/services");
        Files.createDirectories(services);
        Files.writeString(services.resolve(TransportDriver.class.getName()), missing + "\n",
                StandardCharsets.UTF_8);

        final Transports.Discovery discovery;
        try (URLClassLoader loader = new URLClassLoader(new URL[] {classes.toUri().toURL()},
                Transports.class.getClassLoader())) {
            discovery = Transports.discover(ServiceLoader.load(TransportDriver.class, loader).iterator());
        }

        assertThat(discovery.drivers())
                .as("one broken declaration must not take the transport core guarantees down with it")
                .extracting(TransportDriver::name)
                .contains(NioTransportDriver.NAME);
        assertThat(discovery.dropped())
                .as("the declaration that could not be loaded is kept rather than forgotten")
                .hasSize(1);

        final String described = Transports.describe(discovery, null);
        assertThat(described.lines().filter(line -> line.startsWith("  dropped: ")).toList())
                .as("an operator looking for a missing transport sees it and the error that dropped "
                        + "it, rather than a list in which it is silently absent")
                .singleElement(InstanceOfAssertFactories.STRING)
                .contains(missing);
        assertThat(described.lines().filter(line -> line.startsWith("* ")).count())
                .as("the dropped driver changes nothing about which one is selected")
                .isEqualTo(1);
    }

    @Test
    void describeWithNothingDroppedHasNoDroppedLine() {
        final Fake only = new Fake("only", 0, true, null);

        assertThat(Transports.describe(new Transports.Discovery(List.of(only), List.of()), null))
                .isEqualTo("* only (preference 0): available\n");
    }

    private record Fake(String name, int preference, boolean available, Throwable cause)
            implements TransportDriver {

        @Override
        public boolean isAvailable() {
            return this.available;
        }

        @Override
        public @Nullable Throwable unavailabilityCause() {
            return this.cause;
        }

        @Override
        public @NotNull IoHandlerFactory ioHandlerFactory() {
            return NioIoHandler.newFactory();
        }

        @Override
        public @NotNull Class<? extends ServerChannel> serverChannelType() {
            return NioServerSocketChannel.class;
        }

        @Override
        public @NotNull Class<? extends Channel> clientChannelType() {
            return NioSocketChannel.class;
        }
    }
}
