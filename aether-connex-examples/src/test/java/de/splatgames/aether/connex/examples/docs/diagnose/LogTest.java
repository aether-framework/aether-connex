package de.splatgames.aether.connex.examples.docs.diagnose;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class LogTest {

    @Test
    void aDroppedPacketAndAWaitingListenerAreInTheLog(@TempDir final Path directory) throws Exception {
        final Path log = directory.resolve("log.txt");
        final Process program = new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Dslf4j.provider=" + PlainLogProvider.class.getName(),
                "-cp", System.getProperty("java.class.path"),
                LogMain.class.getName())
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            assertThat(program.waitFor(60, TimeUnit.SECONDS)).isTrue();
        } finally {
            program.destroyForcibly();
        }
        final List<String> lines = Files.readAllLines(log);
        assertThat(lines).as(String.join("\n", lines))
                .contains(Output.of("dropped-packet.txt").strip().replace("\n", " "))
                .anyMatch(line -> line.matches("INFO .*StartupChecks - Aether Connex startup checks"))
                .anyMatch(line -> line.matches("TRACE .*BlockedLoopDetector - The event loop \\S+ has not run "
                        + "a task handed to it \\d+ ms ago, so every connection on that loop is waiting. "
                        + "It is blocked in .*"));
    }
}
