package de.splatgames.aether.connex.examples.docs.tls;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** Runs both start programs as two processes, and the certificate commands in a shell. */
@Timeout(120)
class ProgramsTest {

    private static final Path JAVA_PROGRAMS = Path.of(System.getProperty("java.home"), "bin");
    private static final String LISTENING = "Listening on port ";

    @Test
    void theStationReportsToTheCollectorInAnotherProcess() throws Exception {
        final Process collector = start(SecureCollectorProgram.class, "server.p12", "0");
        try (BufferedReader printed = collector.inputReader(StandardCharsets.UTF_8)) {
            final String port = lineAfter(printed, LISTENING);
            final Process station = start(SecureStationProgram.class, "trust.p12", port);
            try {
                assertThat(output(station)).containsAll(lines("station-prints.txt"));
                assertThat(station.waitFor(20, TimeUnit.SECONDS)).isTrue();
                assertThat(station.exitValue()).isZero();
            } finally {
                station.destroyForcibly();
            }
            assertThat(printed.readLine()).isEqualTo(lines("collector-prints.txt").getLast());
        } finally {
            collector.destroy();
            assertThat(collector.waitFor(20, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void nobodyElseCanReadTheKeys(@TempDir final Path folder) throws Exception {
        final List<String> blocks = Stream.of(String.join("\n", lines("make-certificates.sh")).split("# @end"))
                .filter(block -> block.contains("keytool")).toList();
        assertThat(blocks).hasSize(3);
        for (final String block : blocks) {
            final ProcessBuilder shell = new ProcessBuilder("sh", "-c", "set -e; umask 022\n" + block)
                    .directory(folder.toFile()).redirectErrorStream(true);
            shell.environment().put("PATH", JAVA_PROGRAMS + ":" + System.getenv("PATH"));
            shell.environment().put("STOREPASS", new String(TestCertificates.PASSWORD));
            final Process running = shell.start();
            final List<String> printed = output(running);
            assertThat(running.waitFor()).as("%s", printed).isZero();
        }
        try (Stream<Path> files = Files.list(folder)) {
            final List<Path> written = files.toList();
            assertThat(written).extracting(file -> file.getFileName().toString())
                    .contains("authority.p12", "trust.p12", "server.p12", "station.p12");
            for (final Path file : written) {
                assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(file))).as("%s", file)
                        .isEqualTo("rw-------");
            }
        }
    }

    private static String lineAfter(final BufferedReader printed, final String start) throws IOException {
        String line = printed.readLine();
        while (line != null && !line.startsWith(start)) {
            line = printed.readLine();
        }
        assertThat(line).as("a line that starts with " + start).isNotNull();
        return line.substring(start.length());
    }

    private static Process start(final Class<?> program, final String file, final String port) throws IOException {
        final ProcessBuilder builder = new ProcessBuilder(JAVA_PROGRAMS.resolve("java").toString(), "-Xmx256m",
                "-cp", System.getProperty("java.class.path"), program.getName(),
                TestCertificates.file(file).toString(), port).redirectErrorStream(true);
        builder.environment().put("STOREPASS", new String(TestCertificates.PASSWORD));
        return builder.start();
    }

    private static List<String> output(final Process program) throws IOException {
        try (BufferedReader printed = program.inputReader(StandardCharsets.UTF_8)) {
            return printed.lines().toList();
        }
    }

    private static List<String> lines(final String file) throws IOException {
        try (InputStream in = Objects.requireNonNull(ProgramsTest.class.getResourceAsStream(file))) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
        }
    }
}
