package de.splatgames.aether.connex.core.internal;

import io.netty.util.ResourceLeakDetector;
import io.netty.util.Version;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The checks a deployment should have passed before it accepts a connection, run once and reported
 * as one block.
 *
 * <h2>Why this is behavior rather than a document</h2>
 *
 * <p>A checklist in a README is a list somebody was supposed to read. Every item below is something
 * a build cannot answer for a deployment: what a build enforces is what was on the classpath when
 * the artifact was made, and what runs is whatever the deployment actually assembled. A Netty
 * version floor checked by the enforcer says nothing about the jar that ended up in the container,
 * and that floor exists for a hostname-verification failure rather than for tidiness.
 *
 * <p>So the list runs. Each item is either checked here, or named here as one nothing can check,
 * because an item quietly left off a checklist is the one nobody thinks about.
 *
 * <h2>What it does not do</h2>
 *
 * <p>Nothing here refuses to start. These are properties of a deployment rather than mistakes in a
 * protocol, and a framework that refused to accept a connection over one of them would be deciding
 * something the person running it is better placed to decide. The report is written once, at
 * {@code INFO} where everything passed and at {@code WARN} where it did not, through the logging
 * facade like every other line this framework writes.
 *
 * <p>Once, per virtual machine, rather than per connection or per channel: this describes a
 * deployment and not a connection, and a line repeated per connection is a line nobody reads.
 *
 * @author Erik Pförtner
 * @since 0.1.0
 */
public final class StartupChecks {

    private static final Logger LOGGER = LoggerFactory.getLogger(StartupChecks.class);

    /**
     * The Netty version below which this framework is not supported.
     *
     * <p>GHSA-p85m-gvr3-788c is the reason and not tidiness: below this, the OpenSSL path lost
     * hostname verification for a plain {@code javax.net.ssl.X509TrustManager}. The build enforces
     * the same floor, and this repeats it because a build enforces what was on the classpath when
     * the artifact was made rather than what a deployment assembled afterwards.
     */
    private static final String NETTY_FLOOR = "4.2.17.Final";

    private static final AtomicBoolean REPORTED = new AtomicBoolean();

    private StartupChecks() {
    }

    /**
     * Runs the checks and writes the report, the first time it is called in this virtual machine.
     *
     * <p>Every later call returns without doing anything. Callers do not coordinate: this is called
     * from wherever a connection is first about to be served, which is more than one place, and the
     * report describes the deployment rather than the caller.
     */
    public static void reportOnce() {
        if (!REPORTED.compareAndSet(false, true)) {
            return;
        }
        final List<String> passed = new ArrayList<>();
        final List<String> failed = new ArrayList<>();
        final List<String> unanswerable = new ArrayList<>();

        checkTheNettyVersion(passed, failed, unanswerable);
        checkTheLeakDetector(passed, failed);
        nameWhatNothingHereCanCheck(unanswerable);

        report(passed, failed, unanswerable);
    }

    // Read from the jar's own manifest rather than from a property a deployment could set: what is
    // being asked is which Netty is actually loaded, and a build-time property answers which one was
    // meant to be.
    private static void checkTheNettyVersion(final @NotNull List<String> passed,
                                             final @NotNull List<String> failed,
                                             final @NotNull List<String> unanswerable) {
        final Map<String, Version> versions = Version.identify(Version.class.getClassLoader());
        final Version common = versions.get("netty-common");
        if (common == null) {
            unanswerable.add("which Netty version is loaded: no netty-common build info is on this "
                    + "class loader, which a shaded or repackaged jar does. " + NETTY_FLOOR + " or "
                    + "above is what this framework needs, for GHSA-p85m-gvr3-788c");
            return;
        }
        final String artifactVersion = common.artifactVersion();
        if (isAtLeastTheFloor(artifactVersion)) {
            passed.add("Netty " + artifactVersion + " is at or above the " + NETTY_FLOOR + " floor "
                    + "GHSA-p85m-gvr3-788c is the reason for");
        } else {
            failed.add("Netty " + artifactVersion + " is below the " + NETTY_FLOOR + " floor. On the "
                    + "OpenSSL path below that floor, a plain X509TrustManager loses hostname "
                    + "verification (GHSA-p85m-gvr3-788c), so a certificate for any host is "
                    + "accepted for every host");
        }
    }

    // Compared as dotted numbers rather than as text, because "4.2.9.Final" is above "4.2.17.Final"
    // as a string and below it as a version. A qualifier this cannot read leaves the answer to the
    // numbers before it, which is the half that decides the floor.
    private static boolean isAtLeastTheFloor(final @NotNull String version) {
        final String[] found = version.split("[.-]");
        final String[] floor = NETTY_FLOOR.split("[.-]");
        for (int part = 0; part < Math.min(found.length, floor.length); part++) {
            final int a = numberOrMinusOne(found[part]);
            final int b = numberOrMinusOne(floor[part]);
            if (a < 0 || b < 0) {
                return true;
            }
            if (a != b) {
                return a > b;
            }
        }
        return true;
    }

    private static int numberOrMinusOne(final @NotNull String part) {
        try {
            return Integer.parseInt(part);
        } catch (final NumberFormatException notANumber) {
            return -1;
        }
    }

    private static void checkTheLeakDetector(final @NotNull List<String> passed,
                                             final @NotNull List<String> failed) {
        final ResourceLeakDetector.Level level = ResourceLeakDetector.getLevel();
        if (level == ResourceLeakDetector.Level.DISABLED) {
            failed.add("Netty's leak detector is DISABLED, so a buffer this framework or an "
                    + "application handler failed to release is never reported at all. SIMPLE costs "
                    + "almost nothing and is what a deployment wants");
        } else {
            passed.add("Netty's leak detector is at " + level + ", so an unreleased buffer is "
                    + "reported rather than lost");
        }
    }

    // Named rather than omitted. Each of these is a real item on the list and none of them is
    // answerable from inside this virtual machine, which is exactly why they are the ones a
    // deployment forgets.
    private static void nameWhatNothingHereCanCheck(final @NotNull List<String> unanswerable) {
        unanswerable.add("whether the trust material a CryptoStage was built with is the one this "
                + "deployment meant: a certificate chain is checked against what it was configured "
                + "with, and nothing here knows what that should have been");
        unanswerable.add("whether the maximum frame length each protocol was built with is what this "
                + "deployment's peers actually send: it bounds an allocation an attacker drives, and "
                + "only somebody who knows the protocol knows the right number");
        unanswerable.add("whether the phases that carry anything worth protecting declare a security "
                + "level that requires it: the framework enforces what a phase declares and cannot "
                + "know what a phase should have declared");
    }

    private static void report(final @NotNull List<String> passed,
                               final @NotNull List<String> failed,
                               final @NotNull List<String> unanswerable) {
        final StringBuilder block = new StringBuilder("Aether Connex startup checks");
        for (final String line : failed) {
            block.append(System.lineSeparator()).append("  not passed: ").append(line);
        }
        for (final String line : passed) {
            block.append(System.lineSeparator()).append("  passed:     ").append(line);
        }
        for (final String line : unanswerable) {
            block.append(System.lineSeparator()).append("  not checked here, and on the list anyway: ")
                    .append(line);
        }
        if (failed.isEmpty()) {
            LOGGER.info("{}", block);
        } else {
            LOGGER.warn("{}", block);
        }
    }

    /**
     * Lets a test run the report again.
     *
     * <p>The once-per-virtual-machine latch is the point of {@link #reportOnce()}, and a test that
     * could not clear it could only ever observe the first call any other test happened to make.
     */
    static void forgetThatItReportedForTests() {
        REPORTED.set(false);
    }
}
