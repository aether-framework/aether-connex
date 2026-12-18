package de.splatgames.aether.connex.architecture;

import de.splatgames.aether.connex.core.internal.EncryptionGate;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

// "There is no off switch" is a claim about absence, and the only honest way to hold one is to name
// every shape a switch could take and look for each. Three shapes are looked for here: a read of a
// system property or an environment variable, anywhere on the decision path; a field on the gate a
// switch could be stored in; and a parameter on its published method that a caller could pass to
// weaken it. What none of these can see is a call site that simply does not call the gate at all -
// that is what EncryptionGateTest in aether-connex-core covers, by driving every declared route
// into an encrypted phase through a live connection, plus install itself for the initial phase.
//
// DECISION_PATH once named only the gate and its one caller, PhaseSwitch. That missed two things a
// reproduction found: ConnexChannel also calls the gate now, for the one route into an encrypted
// phase that never goes through PhaseSwitch at all - the initial phase, entered by install itself -
// and the level the gate enforces is not read by the gate: EncryptionGate.requireAProtectedChannel
// asks protocol.securityLevel(entering), and that method's own body, in aether-connex-api's
// Protocol, is where a switch could be hidden and still pass every test that only read the two
// files in aether-connex-core. A Boolean.getBoolean early return added to Protocol.securityLevel
// built green against the two-file version of this scan and is exactly the shape the set below now
// catches.
class EncryptionGateHasNoOffSwitchTest {

    // Every file on the path from a live connection's decision to enter an encrypted phase down to
    // the code that actually reads whether the level is met. A package would be the shorter rule and
    // the wrong one, for the same reason LookupPathTest's own documentation gives: a package holds
    // more than this one property, and scoping to it would get suppressed the first time something
    // legitimately needing coordination or configuration joined it. A unit that adds a file to this
    // decision - a new caller, a new place the required level is computed - adds it here.
    private static final List<Path> DECISION_PATH = List.of(
            Path.of("aether-connex-core", "src", "main", "java", "de", "splatgames", "aether", "connex",
                    "core", "internal", "EncryptionGate.java"),
            Path.of("aether-connex-core", "src", "main", "java", "de", "splatgames", "aether", "connex",
                    "PhaseSwitch.java"),
            Path.of("aether-connex-core", "src", "main", "java", "de", "splatgames", "aether", "connex",
                    "ConnexChannel.java"),
            Path.of("aether-connex-api", "src", "main", "java", "de", "splatgames", "aether", "connex",
                    "api", "registry", "Protocol.java"));

    // Every way this repository's dependencies offer to read a value out of the environment the JVM
    // was started in. Netty's own SystemPropertyUtil is named as well as the JDK's System, because
    // core depends on Netty and a switch read through it would be just as much a switch.
    private static final Pattern ENVIRONMENT_READ = Pattern.compile(
            "\\b(?:System\\s*\\.\\s*(?:getProperty|getProperties|getenv|getSecurityManager)"
                    + "|Boolean\\s*\\.\\s*getBoolean"
                    + "|Integer\\s*\\.\\s*getInteger"
                    + "|Long\\s*\\.\\s*getLong"
                    + "|SystemPropertyUtil\\s*\\.\\s*get\\w*"
                    + "|ProcessHandle\\s*\\.\\s*current)\\s*\\(");

    @Test
    void nothingOnTheDecisionPathReadsTheEnvironmentTheJvmWasStartedIn() {
        final List<String> offending = new ArrayList<>();
        for (final Path file : DECISION_PATH) {
            if (!environmentReadsIn(sourceOf(file)).isEmpty()) {
                offending.add(file.toString());
            }
        }

        assertThat(offending)
                .as("a system property or an environment variable is a switch somebody's deployment "
                        + "sets and nobody's review sees, and a gate that can be switched off is off "
                        + "wherever it was - whether the switch sits in the gate itself, in the one "
                        + "place that called it before, or in the method the gate asks for the level "
                        + "a phase requires")
                .isEmpty();
    }

    @Test
    void theScanFindsAPropertyReadWhereverOneIsWritten() {
        assertThat(environmentReadsIn("""
                class Example {
                    void gate() {
                        if (System.getProperty("connex.encryption.gate") != null) {
                            return;
                        }
                        Boolean.getBoolean("connex.skip");
                        SystemPropertyUtil.getBoolean("connex.skip", false);
                    }
                }
                """))
                .as("a scan that recognizes nothing reports nothing and passes for every source in "
                        + "the repository, including one with a switch in it")
                .containsExactly("System.getProperty", "Boolean.getBoolean", "SystemPropertyUtil.getBoolean");
    }

    @Test
    void theScanIgnoresThePhraseWhereItOnlyAppearsInProse() {
        assertThat(environmentReadsIn("""
                class Example {
                    /** Reads no System.getProperty of any kind. */
                    void gate() {
                        String name = "System.getProperty";
                    }
                }
                """))
                .as("this class's own subject is written about in the javadoc of every file it "
                        + "scans, so a scan that read comments and string literals would report the "
                        + "sentence saying the switch does not exist")
                .isEmpty();
    }

    @Test
    void theGateHoldsNoFieldAtAllForASwitchToBeStoredIn() {
        assertThat(EncryptionGate.class.getDeclaredFields())
                .as("a field is where a switch set once would live, and the gate answers from its "
                        + "arguments alone")
                .isEmpty();
    }

    @Test
    void noMethodTheGatePublishesTakesAValueACallerCouldWeakenItWith() {
        final List<String> weakening = new ArrayList<>();
        for (final Method method : EncryptionGate.class.getDeclaredMethods()) {
            for (final Class<?> parameter : method.getParameterTypes()) {
                if (parameter == boolean.class || parameter == Boolean.class
                        || parameter.getName().equals("de.splatgames.aether.connex.api.protocol.SecurityLevel")) {
                    weakening.add(method.getName() + "(" + parameter.getSimpleName() + ")");
                }
            }
        }

        assertThat(weakening)
                .as("the level a phase requires is read off the protocol the connection was "
                        + "installed with rather than handed in beside it, so there is no argument "
                        + "that says how hard to check")
                .isEmpty();
    }

    @Test
    void everyFileOnTheDecisionPathIsWhereThisRepositoryKeepsIt() {
        assertThat(DECISION_PATH).as("a set that resolves to nothing is four rules reporting green "
                + "over an empty codebase").isNotEmpty();
        assertThat(sourceOf(DECISION_PATH.get(0))).contains("class EncryptionGate");
        assertThat(sourceOf(DECISION_PATH.get(1))).contains("EncryptionGate.requireAProtectedChannel(");
        assertThat(sourceOf(DECISION_PATH.get(2))).contains("EncryptionGate.requireAProtectedChannel(");
        assertThat(sourceOf(DECISION_PATH.get(3))).contains("securityLevel(");
    }

    private static List<String> environmentReadsIn(final String source) {
        final Matcher reads = ENVIRONMENT_READ.matcher(withLiteralsAndCommentsMasked(source));
        final List<String> found = new ArrayList<>();
        while (reads.find()) {
            found.add(reads.group().replaceAll("\\s", "").replaceAll("\\($", ""));
        }
        return found;
    }

    private static String sourceOf(final Path relative) {
        final Path file = RepositoryRoot.path().resolve(relative);
        assertThat(Files.isRegularFile(file)).as("source file must exist: " + file).isTrue();
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (final IOException cause) {
            throw new UncheckedIOException("Failed to read " + file, cause);
        }
    }

    // Blanks what a comment and a string literal hold, keeping every other character where it was so
    // that a phrase written about the rule is not read as the rule being broken.
    private static String withLiteralsAndCommentsMasked(final String source) {
        final StringBuilder masked = new StringBuilder(source.length());
        int index = 0;
        while (index < source.length()) {
            if (source.startsWith("//", index)) {
                while (index < source.length() && source.charAt(index) != '\n') {
                    masked.append(' ');
                    index++;
                }
            } else if (source.startsWith("/*", index)) {
                final int end = source.indexOf("*/", index);
                final int stop = end < 0 ? source.length() : end + 2;
                for (; index < stop; index++) {
                    masked.append(source.charAt(index) == '\n' ? '\n' : ' ');
                }
            } else if (source.charAt(index) == '"' || source.charAt(index) == '\'') {
                final char quote = source.charAt(index);
                masked.append(' ');
                index++;
                while (index < source.length() && source.charAt(index) != quote) {
                    if (source.charAt(index) == '\\' && index + 1 < source.length()) {
                        masked.append("  ");
                        index += 2;
                        continue;
                    }
                    masked.append(source.charAt(index) == '\n' ? '\n' : ' ');
                    index++;
                }
                if (index < source.length()) {
                    masked.append(' ');
                    index++;
                }
            } else {
                masked.append(source.charAt(index));
                index++;
            }
        }
        return masked.toString();
    }
}
