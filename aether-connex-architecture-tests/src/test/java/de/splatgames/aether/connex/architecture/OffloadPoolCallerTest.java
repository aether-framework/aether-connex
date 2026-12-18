package de.splatgames.aether.connex.architecture;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaCodeUnitAccess;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

// OrderedOffloadDispatcher hands a connection its offload thread through two overloads, and which of
// them a caller reaches decides who remembers the choice. forConnection() chooses and remembers
// nothing, so the caller keys the choice on its own identity as well as on the channel;
// forConnection(Channel) remembers on the channel itself, and one channel carries one record, so two
// pools asked about one channel get a thread each and a pinning only for whichever asked last.
//
// This module is the one place that sees every module's main classes at once, so it is where "no
// production caller" can be a claim about the reactor rather than about one module. The two tests
// below are each other's control: the second finds a real caller through the same scan the first
// requires to find none, so a first test passing because the scan sees nothing at all would fail the
// second.
//
// What this reads is a call or a method reference in a class file. A javadoc snippet naming an
// overload is text and not a call, and no rule here sees one.
class OffloadPoolCallerTest {

    private static final String DISPATCHER =
            "de.splatgames.aether.connex.core.internal.OrderedOffloadDispatcher";

    private static final String CHANNEL = "io.netty.channel.Channel";

    private static final String CONNEX_CHANNEL = "de.splatgames.aether.connex.ConnexChannel";

    // This scan sees a module's classes only if that module is a test dependency of
    // aether-connex-architecture-tests; a module added later without such a dependency line is
    // invisible to it, the same limitation ModuleBoundaryTest already lives with.
    private static final JavaClasses PRODUCTION = new ClassFileImporter()
            .withImportOption(new ImportOption.DoNotIncludeTests())
            .importPackages("de.splatgames.aether.connex");

    @Test
    void noProductionClassAsksTheOffloadPoolForAThreadKeyedOnAChannel() {
        assertThat(productionCallersOf("forConnection", CHANNEL))
                .as("the channel-keyed overload keeps its record on the channel, where one pool's "
                        + "choice is the only one a channel can hold; production wiring remembers the "
                        + "choice itself instead, and a caller added here would be taking that "
                        + "decision back out of the class that makes it")
                .isEmpty();
    }

    @Test
    void theOnlyProductionCallerOfTheChannelLessOverloadIsTheClassThatInstallsAConnection() {
        assertThat(productionCallersOf("forConnection"))
                .as("one connection has one offload thread for its whole life, and the class that "
                        + "installs a connection is the one place that chooses it and writes it down; "
                        + "a second caller would hand the same connection a second thread and split "
                        + "its work across two")
                .containsExactly(CONNEX_CHANNEL);
    }

    private static Set<String> productionCallersOf(final String method, final String... parameters) {
        final Set<String> callers = new TreeSet<>();
        for (final JavaCodeUnitAccess<?> call : PRODUCTION.get(DISPATCHER).getMethod(method, parameters)
                .getAccessesToSelf()) {
            callers.add(call.getOriginOwner().getName());
        }
        return callers;
    }
}
