package de.splatgames.aether.connex.apt;

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import javax.tools.Diagnostic;
import javax.tools.JavaFileObject;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.stream.LongStream;

import static de.splatgames.aether.connex.apt.ProcessorHarness.Compilation;
import static de.splatgames.aether.connex.apt.ProcessorHarness.Source;
import static de.splatgames.aether.connex.apt.ProcessorHarness.compile;
import static org.assertj.core.api.Assertions.assertThat;

// A seeded property over the shapes a listener interface and a packet record can take: nested in
// classes at any depth and with any modifier, extending another interface, plain or generic, with
// methods that return nothing or a value, overridden by a default or not. Whatever the shape, the
// compilation either succeeds or fails with numbered refusals at the declarations the developer
// wrote - never with an error inside a file the processor generated. Each failure of #19 and #20
// was a shape for which that rule did not hold.
class GeneratedSourceAlwaysCompilesPropertyTest {

    private static final String[] MODIFIERS = {"", "public ", "protected ", "private "};

    private static final String[] PARAMETERS = {"int", "long", "String", "byte[]", "java.util.List<String>"};

    private static final String[] RESULTS = {"void", "void", "void", "int", "boolean", "String"};

    static LongStream seeds() {
        return LongStream.rangeClosed(1L, 40L);
    }

    @ParameterizedTest
    @MethodSource("seeds")
    void everyShapeCompilesOrIsRefusedAtItsDeclaration(final long seed, @TempDir final Path work)
            throws Exception {
        final Random random = new Random(seed);
        final List<Source> sources = new ArrayList<>();
        final String base = random.nextBoolean() ? baseInterface(random, sources) : null;
        sources.add(new Source("Holder.java", holder(random, base)));

        final Compilation compilation = compile(work, sources.toArray(Source[]::new));

        for (final Diagnostic<? extends JavaFileObject> error : compilation.errors()) {
            final Path file = Path.of(error.getSource().toUri());
            assertThat(file.startsWith(compilation.generatedSources()))
                    .as("seed %d: an error inside a generated file: %s%n%s", seed, error.getMessage(null), sources)
                    .isFalse();
            assertThat(error.getMessage(null))
                    .as("seed %d: a refusal of the processor carries its number%n%s", seed, sources)
                    .matches("(?s)AC5\\d{3}: .*");
        }
    }

    private static String baseInterface(final Random random, final List<Source> sources) {
        final boolean generic = random.nextBoolean();
        final StringBuilder body = new StringBuilder();
        final int methods = random.nextInt(3);
        for (int index = 0; index < methods; index++) {
            body.append("    ").append(RESULTS[random.nextInt(RESULTS.length)]).append(" base").append(index)
                    .append('(').append(generic && random.nextBoolean() ? "T" : pick(random, PARAMETERS))
                    .append(" value);\n");
        }
        sources.add(new Source("Base.java", """
                package probe;

                public interface Base%s extends de.splatgames.aether.connex.api.packet.PacketListener {
                %s}
                """.formatted(generic ? "<T>" : "", body)));
        return generic ? "Base<String>" : "Base";
    }

    private static String holder(final Random random, final String base) {
        final StringBuilder out = new StringBuilder("""
                package probe;

                import de.splatgames.aether.connex.api.annotation.ListenerAdapter;
                import de.splatgames.aether.connex.api.annotation.PacketType;
                import de.splatgames.aether.connex.api.annotation.Wire;
                import de.splatgames.aether.connex.api.buffer.PacketBuffer;
                import de.splatgames.aether.connex.api.packet.Packet;
                import de.splatgames.aether.connex.api.packet.PacketListener;
                import de.splatgames.aether.connex.api.protocol.PacketDirection;

                public class Holder {
                """);
        final int depth = random.nextInt(3);
        for (int level = 0; level < depth; level++) {
            out.append(pick(random, MODIFIERS)).append("static class Level").append(level).append(" {\n");
        }
        out.append(listener(random, base));
        out.append(packet(random));
        out.append("}\n".repeat(depth));
        out.append("}\n");
        return out.toString();
    }

    private static String listener(final Random random, final String base) {
        final StringBuilder out = new StringBuilder("@ListenerAdapter\n")
                .append(pick(random, MODIFIERS)).append("interface Listening extends ")
                .append(base == null ? "PacketListener" : base).append(" {\n");
        final int methods = random.nextInt(4);
        for (int index = 0; index < methods; index++) {
            out.append("    ").append(pick(random, RESULTS)).append(" on").append(index).append('(')
                    .append(pick(random, PARAMETERS)).append(" value);\n");
        }
        if (base != null && random.nextBoolean()) {
            out.append("    @Override\n    String toString();\n");
        }
        return out.append("}\n").toString();
    }

    private static String packet(final Random random) {
        return """
                @PacketType(phase = "login", direction = PacketDirection.TO_ACCEPTOR)
                %srecord Reading(@Wire(Wire.Encoding.VAR_INT) int sensor, @Wire.Text(maxBytes = 8) String unit)
                        implements Packet<PacketListener> {
                    @Override
                    public void write(final PacketBuffer buffer) {
                    }

                    @Override
                    public void handle(final PacketListener listener) {
                    }
                }
                """.formatted(pick(random, MODIFIERS));
    }

    private static String pick(final Random random, final String[] choices) {
        return choices[random.nextInt(choices.length)];
    }
}
