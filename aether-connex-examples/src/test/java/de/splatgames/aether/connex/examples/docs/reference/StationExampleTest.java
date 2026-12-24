package de.splatgames.aether.connex.examples.docs.reference;

import de.splatgames.aether.connex.Connex;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Runs both programs of the page "The station example" against each other and compares what they print.
 *
 * <p>The page shows complete files with their imports. The other pages show parts of the classes in
 * {@code docs.station}, so the second test keeps both sets equal.</p>
 */
class StationExampleTest {

    private static final String FOLDER =
            "aether-connex-examples/src/test/java/de/splatgames/aether/connex/examples/docs";
    private static final List<String> SHARED = List.of("StationProtocol", "Login", "LoginAccepted", "Reading",
            "ReadingStored", "LoginListener", "LoginAnswerListener", "ReadingListener", "ReadingAnswerListener",
            "Collector", "Station");

    @Test
    void theStationReportsAndTheCollectorStores() throws Exception {
        List<String> collector = Collections.synchronizedList(new ArrayList<>());
        try (Connex.Server server = CollectorProgram.start(
                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0),
                reading -> collector.add("Stored " + reading))) {
            ReadingStored answer = StationProgram.report(server.localAddress(), new Reading(1, -125));
            assertThat(answer).isEqualTo(new ReadingStored(1));
            Vectors.assertEqualToResource("collector-prints.txt", List.copyOf(collector));
            Vectors.assertEqualToResource("station-prints.txt", List.of(answer.toString()));
        }
    }

    @Test
    void theFilesOfThePageEqualTheSharedClasses() throws IOException {
        Path root = Path.of("").toAbsolutePath();
        while (root != null && !Files.isDirectory(root.resolve(FOLDER))) {
            root = root.getParent();
        }
        assertThat(root).as("folder that contains " + FOLDER).isNotNull();
        for (String name : SHARED) {
            assertThat(code(root.resolve(FOLDER + "/reference/" + name + ".java"))).as(name)
                    .isEqualTo(code(root.resolve(FOLDER + "/station/" + name + ".java")));
        }
    }

    /** Returns the imports and the code of a file without its package, comments, markers, and empty lines. */
    private static List<String> code(Path file) throws IOException {
        return Files.readAllLines(file).stream()
                .filter(line -> !line.isBlank() && !line.startsWith("package ") && !line.startsWith("/**")
                        && !line.strip().startsWith("//"))
                .toList();
    }
}
