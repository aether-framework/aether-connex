package de.splatgames.aether.connex.apt;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static de.splatgames.aether.connex.apt.ProcessorHarness.Compilation;
import static de.splatgames.aether.connex.apt.ProcessorHarness.Source;
import static de.splatgames.aether.connex.apt.ProcessorHarness.compile;
import static de.splatgames.aether.connex.apt.ProcessorHarness.lineOf;
import static de.splatgames.aether.connex.apt.ProcessorHarness.packet;
import static org.assertj.core.api.Assertions.assertThat;

class PacketProcessorVisibleTypeTest {

    private static Source packetDeclaring(final String component, final String nested) {
        return new Source("Guarded.java", """
                package probe;

                import de.splatgames.aether.connex.api.annotation.Element;
                import de.splatgames.aether.connex.api.annotation.PacketType;
                import de.splatgames.aether.connex.api.annotation.Wire;
                import de.splatgames.aether.connex.api.buffer.PacketBuffer;
                import de.splatgames.aether.connex.api.packet.Packet;
                import de.splatgames.aether.connex.api.packet.PacketListener;
                import de.splatgames.aether.connex.api.protocol.PacketDirection;
                import java.util.List;

                @PacketType(phase = "login", direction = PacketDirection.TO_ACCEPTOR)
                public record Guarded(%s) implements Packet<Guarded.Listener> {

                    %s

                    public interface Listener extends PacketListener {
                    }

                    @Override
                    public void write(final PacketBuffer buffer) {
                    }

                    @Override
                    public void handle(final Listener listener) {
                    }
                }
                """.formatted(component, nested));
    }

    @Test
    void anEnumOnlyThePacketCanSeeIsRefusedInsteadOfWrittenIntoAFileThatCannotName(
            @TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work, packetDeclaring(
                "@Wire(Wire.Encoding.ENUM_ORDINAL) Guarded.Mood mood",
                "private enum Mood { CALM, LOUD }"));

        assertThat(compilation.errorMessages())
                .as("the codec is generated beside the packet, so a private enum is out of its "
                        + "reach; without this the enum is written into the generated file and javac "
                        + "refuses that file with has private access, against source the developer "
                        + "never wrote and cannot edit")
                .anySatisfy(message -> assertThat(message)
                        .contains("AC5025")
                        .contains("probe.Guarded.Mood")
                        .contains("package-private"));
        assertThat(compilation.generatedFile("GuardedCodec"))
                .as("the refusal has to come before anything is generated: a file that names a type "
                        + "it cannot see is what this refuses, so writing one and reporting the "
                        + "problem afterwards would be the same defect with a better message")
                .doesNotExist();
    }

    @Test
    void aTypeThatIsNotAnEnumAndOnlyThePacketCanSeeIsRefusedTheSameWay(
            @TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work, packetDeclaring(
                "@Element(maxElements = 4, of = Wire.Encoding.ENUM_ORDINAL) List<Guarded.Rank> ranks",
                "private enum Rank { FIRST, SECOND }"));

        assertThat(compilation.errorMessages())
                .as("the question is whether the generated file can name the type, not what kind of "
                        + "type it is; the repeated position reaches the renderer through its own "
                        + "call and would otherwise be a second instance of one defect")
                .anySatisfy(message -> assertThat(message)
                        .contains("AC5025")
                        .contains("probe.Guarded.Rank"));
    }

    @Test
    void aTypeNestedInsideAPrivateTypeIsRefusedEvenThoughItIsNotItselfPrivate(
            @TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work, packetDeclaring(
                "@Wire(Wire.Encoding.ENUM_ORDINAL) Guarded.Outer.Mood mood",
                "private static final class Outer { enum Mood { CALM, LOUD } }"));

        assertThat(compilation.errorMessages())
                .as("Mood is not private and its own modifiers say nothing is wrong; what puts it "
                        + "out of reach is the private type it sits in, so the check walks the "
                        + "enclosing types rather than reading one modifier")
                .anySatisfy(message -> assertThat(message)
                        .contains("AC5025")
                        .contains("probe.Guarded.Outer"));
    }

    @Test
    void aPackagePrivateTypeBesideThePacketIsAccepted(@TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work,
                new Source("Mood.java", "package probe;\n\nenum Mood { CALM, LOUD }\n"),
                packet("@Wire(Wire.Encoding.ENUM_ORDINAL) Mood mood"));

        assertThat(compilation.errorMessages())
                .as("what the codec needs is not a public type - it is generated into this package, "
                        + "so a package-private one beside the packet is enough, and refusing that "
                        + "would be a rule about visibility rather than about reach")
                .isEmpty();
        assertThat(compilation.succeeded())
                .as("and the generated file compiles alongside the packet in the same task, which "
                        + "is what says the type really was in reach rather than merely allowed")
                .isTrue();
    }

    @Test
    void aPrivatePacketRecordIsRefusedOnceAtTheRecordInsteadOfFailingInsideItsCodec(
            @TempDir final Path work) throws Exception {
        final Source outer = new Source("Outer.java", """
                package probe;

                import de.splatgames.aether.connex.api.annotation.PacketType;
                import de.splatgames.aether.connex.api.annotation.Wire;
                import de.splatgames.aether.connex.api.buffer.PacketBuffer;
                import de.splatgames.aether.connex.api.packet.Packet;
                import de.splatgames.aether.connex.api.packet.PacketListener;
                import de.splatgames.aether.connex.api.protocol.PacketDirection;

                class Outer {
                    interface Listener extends PacketListener {
                    }

                    @PacketType(phase = "login", direction = PacketDirection.TO_ACCEPTOR)
                    private record Hidden(@Wire(Wire.Encoding.INT) int id) implements Packet<Listener> {
                        @Override
                        public void write(final PacketBuffer buffer) {
                            buffer.writeInt(this.id);
                        }

                        @Override
                        public void handle(final Listener listener) {
                        }
                    }

                    private static final class Shut {
                        @PacketType(phase = "login", direction = PacketDirection.TO_ACCEPTOR)
                        record Inside(@Wire(Wire.Encoding.INT) int id) implements Packet<Listener> {
                            @Override
                            public void write(final PacketBuffer buffer) {
                                buffer.writeInt(this.id);
                            }

                            @Override
                            public void handle(final Listener listener) {
                            }
                        }
                    }
                }
                """);
        final Compilation compilation = compile(work, outer);

        assertThat(compilation.errors())
                .as("one numbered refusal per record, at the record, and nothing from a generated file")
                .hasSize(2)
                .allSatisfy(error -> assertThat(error.getMessage(null)).contains("AC5027"))
                .anySatisfy(error -> {
                    assertThat(error.getMessage(null)).contains("probe.Outer.Hidden is annotated");
                    assertThat(error.getLineNumber()).isEqualTo(lineOf(outer, "private record Hidden"));
                })
                .anySatisfy(error -> assertThat(error.getMessage(null)).contains("nested inside probe.Outer.Shut"));
        assertThat(compilation.generatedFile("Outer_HiddenCodec")).doesNotExist();
        assertThat(compilation.generatedFile("Outer_Shut_InsideCodec")).doesNotExist();
    }
}
