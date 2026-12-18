package de.splatgames.aether.connex.apt;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.Diagnostic;
import javax.tools.JavaFileObject;
import java.nio.file.Path;

import static de.splatgames.aether.connex.apt.ProcessorHarness.Compilation;
import static de.splatgames.aether.connex.apt.ProcessorHarness.Source;
import static de.splatgames.aether.connex.apt.ProcessorHarness.compile;
import static de.splatgames.aether.connex.apt.ProcessorHarness.lineOf;
import static org.assertj.core.api.Assertions.assertThat;

// A compile-time mistake has an element, not a stack frame. Reporting against the element is what
// lets javac resolve the file and the line itself, which is also what an IDE turns into a link; a
// processor that computed a position of its own would need the compiler's internal trees and would
// still be reporting a position javac did not agree with.
class PacketProcessorLocationTest {

    private static final Source PROBE = new Source("Probe.java", """
            package probe;

            import de.splatgames.aether.connex.api.annotation.PacketType;
            import de.splatgames.aether.connex.api.annotation.Wire;
            import de.splatgames.aether.connex.api.buffer.PacketBuffer;
            import de.splatgames.aether.connex.api.packet.Packet;
            import de.splatgames.aether.connex.api.packet.PacketListener;
            import de.splatgames.aether.connex.api.protocol.PacketDirection;

            @PacketType(phase = "login", direction = PacketDirection.TO_ACCEPTOR)
            public record Probe(
                    @Wire(Wire.Encoding.VAR_INT) int protocolVersion,
                    @Wire.Text(maxBytes = 0) String username)
                    implements Packet<Probe.Listener> {

                public interface Listener extends PacketListener {
                }

                @Override
                public void write(final PacketBuffer buffer) {
                }

                @Override
                public void handle(final Listener listener) {
                }
            }
            """);

    @Test
    void aRefusalNamesTheFileAndTheLineOfTheComponentThatCausedIt(@TempDir final Path work)
            throws Exception {
        final Compilation compilation = compile(work, PROBE);

        assertThat(compilation.succeeded()).isFalse();
        final Diagnostic<? extends JavaFileObject> refusal = compilation.errors().getFirst();

        assertThat(refusal.getSource())
                .as("javac resolves the source itself once the report names an element")
                .isNotNull();
        assertThat(refusal.getSource().getName()).endsWith("Probe.java");
        assertThat(refusal.getLineNumber())
                .as("the line reported must be the component that carries the mistake, not the "
                        + "packet declaration above it")
                .isEqualTo(lineOf(PROBE, "@Wire.Text(maxBytes = 0)"));
    }

    @Test
    void aRefusalAboutTheAnnotatedTypeNamesTheLineOfTheTypeDeclaration(@TempDir final Path work)
            throws Exception {
        final Source probe = new Source("Probe.java", """
                package probe;

                import de.splatgames.aether.connex.api.annotation.PacketType;
                import de.splatgames.aether.connex.api.annotation.Wire;
                import de.splatgames.aether.connex.api.protocol.PacketDirection;

                @PacketType(phase = "login", direction = PacketDirection.TO_ACCEPTOR)
                public record Probe(@Wire(Wire.Encoding.VAR_INT) int protocolVersion) {
                }
                """);
        final Compilation compilation = compile(work, probe);

        assertThat(compilation.succeeded()).isFalse();
        final Diagnostic<? extends JavaFileObject> refusal = compilation.errors().getFirst();

        assertThat(refusal.getSource().getName()).endsWith("Probe.java");
        assertThat(refusal.getLineNumber()).isEqualTo(lineOf(probe, "public record Probe("));
    }

    @Test
    void aRefusalCarriesTheCodeTheDescriptionAndTheActionInThatOrder(@TempDir final Path work)
            throws Exception {
        final Compilation compilation = compile(work, PROBE);

        assertThat(compilation.errorMessages())
                .as("a reader of a compile-time report and a reader of a runtime diagnostic must "
                        + "find the same four things in the same order; only the location is "
                        + "rendered by javac here instead of being written into the line")
                .singleElement()
                .isEqualTo("AC5002: @Wire.Text on component username states maxBytes = 0, which is "
                        + "outside the range this read can use: a read refuses a maximum that is not "
                        + "greater than zero. Fix: State a maxBytes between 1 and 2097151, chosen "
                        + "for what this component is worth allocating for.");
    }
}
