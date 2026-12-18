package de.splatgames.aether.connex.architecture;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaConstructorCall;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

// Every place this framework starts a thread, and what stops it. The question behind this is one a
// build cannot answer on its own: whether a published API can stop what a class started. That is a
// statement about a call chain and about an application's own lifecycle, and no rule over class
// files reaches it - which is why the facade's own end-to-end proof lives in aether-connex-core,
// where ConnexOffloadShutdownTest drives a whole lifecycle over an offloaded phase and asserts the
// live non-daemon threads return to the baseline.
//
// What is checkable here is smaller and still worth having: which classes construct a thread or a
// pool at all. That set is compared in both directions against the set named below, so a site added
// later fails as uncovered and a site removed fails as stale. A one-way list would go stale the day
// somebody adds a pool and nobody adds a line, which is the shape this repository has already been
// burned by twice.
//
// The site this rule is quietest about is the one that matters least: a daemon thread cannot keep a
// virtual machine from exiting, so a site that only starts daemons needs no published stop at all.
class ThreadSiteTest {

    private static final JavaClasses PRODUCTION = new ClassFileImporter()
            .withImportOption(new ImportOption.DoNotIncludeTests())
            .importPackages("de.splatgames.aether.connex");

    private static final Set<String> THREAD_STARTING_TYPES = Set.of(
            // Non-daemon. The two event loop groups the facade builds, both stopped by
            // Connex.Server.close() and by the client connection's own close, and both proved by
            // ConnexOffloadShutdownTest's lifecycle assertion rather than by this rule.
            "io.netty.channel.MultiThreadIoEventLoopGroup",
            // Non-daemon. One pool per ConnexChannel that declares an offloaded phase, stopped by
            // ConnexChannel.shutdownOffloadedDelivery, which the facade calls on both paths.
            "io.netty.util.concurrent.DefaultEventExecutorGroup",
            // Daemon, set at the site with its reason: a watch nobody released must not be what
            // keeps a virtual machine from exiting. Nothing published stops it and nothing needs to.
            "java.lang.Thread");

    @Test
    void everyTypeThisFrameworkStartsAThreadWithIsOneThisCheckNames() {
        assertThat(threadStartingTypesConstructedInProduction())
                .as("a thread this framework starts and nothing published stops is a virtual machine "
                        + "that does not exit, which this repository has already shipped once and "
                        + "measured at a thousand live threads on a reconnect loop. Read in both "
                        + "directions: a type added here without a line above fails as uncovered, and "
                        + "a line above that names nothing fails as stale, so the list cannot go "
                        + "quietly out of date in either direction")
                .containsExactlyInAnyOrderElementsOf(THREAD_STARTING_TYPES);
    }

    private static Set<String> threadStartingTypesConstructedInProduction() {
        final Set<String> constructed = new TreeSet<>();
        for (final JavaClass declared : PRODUCTION) {
            for (final JavaConstructorCall call : declared.getConstructorCallsFromSelf()) {
                final String target = call.getTargetOwner().getName();
                if (startsAThread(target)) {
                    constructed.add(target);
                }
            }
        }
        return constructed;
    }

    // Netty's own pools are named rather than matched by shape, because a class file says nothing
    // about whether a type starts a thread and a name-shaped guess would catch an ExecutorService
    // that runs on the caller as readily as one that does not.
    private static boolean startsAThread(final String type) {
        return type.equals("java.lang.Thread")
                || type.startsWith("io.netty.channel.MultiThreadIo")
                || type.startsWith("io.netty.util.concurrent.DefaultEventExecutorGroup")
                || type.startsWith("java.util.concurrent.ThreadPoolExecutor");
    }
}
