package de.splatgames.aether.connex.benchmarks;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

// This module had no test source root at all, which is why none of the properties below had ever
// been checked by anything. The constraint that shapes what may live here is that a test source root
// makes surefire run during every verify, so nothing here may run a benchmark: what a benchmark
// asserts is checked by running it, on a schedule, in .github/workflows/benchmarks.yml. What is
// checked here is what a benchmark's own source says about itself, which costs a file read.
class BenchmarkGateTest {

    private static final Path SOURCES =
            Path.of("src", "main", "java", "de", "splatgames", "aether", "connex", "benchmarks");

    // A wall-clock figure moves with whatever else the machine is doing. An allocation per operation
    // does not, which is the whole reason every assertion in this module reads one - and a wall-clock
    // assertion added later would fail on a busy runner for a reason that is not a regression, which
    // is the failure that teaches a team to ignore a gate.
    private static final Pattern WALL_CLOCK_METRIC = Pattern.compile(
            "getPrimaryResult\\s*\\(|\"(?:gc\\.alloc\\.rate|thrpt|avgt|sample|ss)\"");

    private static final String ALLOCATION_PER_OPERATION = "gc.alloc.rate.norm";

    @Test
    void noAssertionInThisModuleReadsAWallClockFigure() {
        final Map<String, List<String>> reading = new TreeMap<>();
        for (final Map.Entry<String, String> source : benchmarkSources().entrySet()) {
            final List<String> lines = new ArrayList<>();
            final Matcher metric = WALL_CLOCK_METRIC.matcher(stripComments(source.getValue()));
            while (metric.find()) {
                lines.add(metric.group());
            }
            if (!lines.isEmpty()) {
                reading.put(source.getKey(), lines);
            }
        }

        assertThat(reading)
                .as("every figure this module asserts on is an allocation per operation, which is the "
                        + "same on a busy machine as on an idle one. A wall-clock assertion fails on "
                        + "a loaded runner for a reason that is not a regression, and a gate that "
                        + "fails for reasons that are not regressions is a gate a team learns to "
                        + "ignore. gc.alloc.rate.norm is normalized per operation and is the one "
                        + "spelling that is not caught here")
                .isEmpty();
    }

    @Test
    void everyForkThatMeasuresAllocationTurnsTheLeakDetectorOff() {
        final List<String> withoutIt = new ArrayList<>();
        for (final Map.Entry<String, String> source : benchmarkSources().entrySet()) {
            final String text = stripComments(source.getValue());
            if (!text.contains(ALLOCATION_PER_OPERATION)) {
                continue;
            }
            if (!text.contains("io.netty.leakDetection.level=disabled")) {
                withoutIt.add(source.getKey());
            }
        }

        assertThat(withoutIt)
                .as("the leak detector samples allocations and allocates while it does it, so a fork "
                        + "measuring allocation per operation with it on measures the detector as "
                        + "well - and the budget then passes or fails on a setting rather than on "
                        + "the code under test")
                .isEmpty();
    }

    @Test
    void theCheckAboveIsReadingSourcesRatherThanFindingNothingToRead() {
        assertThat(benchmarkSources())
                .as("both checks pass over an empty set as readily as over a clean one, so what has "
                        + "to be pinned is that there is something to read: this is the control for "
                        + "the two above")
                .isNotEmpty()
                .containsKey("CodecBenchmark.java");
    }

    private static Map<String, String> benchmarkSources() {
        final Map<String, String> sources = new TreeMap<>();
        try (var files = Files.walk(SOURCES)) {
            for (final Path file : files.filter(Files::isRegularFile).toList()) {
                if (file.getFileName().toString().endsWith(".java")) {
                    sources.put(file.getFileName().toString(),
                            Files.readString(file, StandardCharsets.UTF_8));
                }
            }
        } catch (final IOException e) {
            throw new UncheckedIOException("Failed to read " + SOURCES.toAbsolutePath(), e);
        }
        return sources;
    }

    // A metric named in prose is documentation and not an assertion, and this module's javadoc names
    // every one of them repeatedly.
    private static String stripComments(final String source) {
        return source.replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("//[^\n]*", "");
    }
}
