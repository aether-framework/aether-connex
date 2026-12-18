package de.splatgames.aether.connex.apt;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static de.splatgames.aether.connex.apt.ProcessorHarness.Compilation;
import static de.splatgames.aether.connex.apt.ProcessorHarness.Source;
import static de.splatgames.aether.connex.apt.ProcessorHarness.compile;
import static de.splatgames.aether.connex.apt.ProcessorHarness.packet;
import static org.assertj.core.api.Assertions.assertThat;

class PacketProcessorPacketTypeTest {

    @Test
    void aRecordAnnotatedAsAPacketIsAccepted(@TempDir final Path work) throws Exception {
        final Compilation compilation =
                compile(work, packet("@Wire.Text(maxBytes = 16) String username"));

        assertThat(compilation.errorMessages())
                .as("every worked example this project ships is a record, and a record's element "
                        + "kind is RECORD rather than CLASS, so a concreteness check written against "
                        + "CLASS alone would refuse all of them")
                .isEmpty();
        assertThat(compilation.succeeded()).isTrue();
    }

    // A generator that reads members in field declaration order and writes new Type(a, b, ...) has
    // no way to learn whether Probe's own constructor actually binds them in that order - two
    // components of the same type and a constructor that happens to reverse them would decode every
    // packet with those two fields swapped, silently, and no diagnostic here or anywhere else would
    // say so. A record's canonical constructor cannot have that problem, which is why this is refused
    // rather than accepted the way it once was.
    @Test
    void aConcreteClassImplementingPacketIsRefusedRatherThanRiskingAReversedConstructor(
            @TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work, new Source("Probe.java", """
                package probe;

                import de.splatgames.aether.connex.api.annotation.PacketType;
                import de.splatgames.aether.connex.api.annotation.Wire;
                import de.splatgames.aether.connex.api.buffer.PacketBuffer;
                import de.splatgames.aether.connex.api.packet.Packet;
                import de.splatgames.aether.connex.api.packet.PacketListener;
                import de.splatgames.aether.connex.api.protocol.PacketDirection;

                @PacketType(phase = "login", direction = PacketDirection.TO_ACCEPTOR)
                public final class Probe implements Packet<Probe.Listener> {

                    @Wire(Wire.Encoding.VAR_INT)
                    private final int protocolVersion;

                    public Probe(final int protocolVersion) {
                        this.protocolVersion = protocolVersion;
                    }

                    public interface Listener extends PacketListener {
                    }

                    @Override
                    public void write(final PacketBuffer buffer) {
                        buffer.writeVarInt(this.protocolVersion);
                    }

                    @Override
                    public void handle(final Listener listener) {
                    }
                }
                """));

        assertThat(compilation.succeeded()).isFalse();
        assertThat(compilation.errorMessages())
                .as("a class that cannot be a record keeps the hand-written codec this framework has "
                        + "always supported; it does not get a generated one nobody can verify the "
                        + "binding of")
                .anyMatch(message -> message.startsWith("AC5004: Class probe.Probe")
                        && message.contains("Declare this type as a record"));
    }

    @Test
    void anInterfaceAnnotatedAsAPacketIsRefused(@TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work, new Source("Probe.java", """
                package probe;

                import de.splatgames.aether.connex.api.annotation.PacketType;
                import de.splatgames.aether.connex.api.packet.Packet;
                import de.splatgames.aether.connex.api.packet.PacketListener;
                import de.splatgames.aether.connex.api.protocol.PacketDirection;

                @PacketType(phase = "login", direction = PacketDirection.TO_ACCEPTOR)
                public interface Probe extends Packet<PacketListener> {
                }
                """));

        assertThat(compilation.succeeded()).isFalse();
        assertThat(compilation.errorMessages())
                .as("an interface has no instance to carry onto a buffer, which is the mistake the "
                        + "registry already reports as AC1014 when a protocol is built")
                .anyMatch(message -> message.startsWith("AC1014: Interface probe.Probe"));
    }

    @Test
    void anAbstractClassAnnotatedAsAPacketIsRefused(@TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work, new Source("Probe.java", """
                package probe;

                import de.splatgames.aether.connex.api.annotation.PacketType;
                import de.splatgames.aether.connex.api.buffer.PacketBuffer;
                import de.splatgames.aether.connex.api.packet.Packet;
                import de.splatgames.aether.connex.api.packet.PacketListener;
                import de.splatgames.aether.connex.api.protocol.PacketDirection;

                @PacketType(phase = "login", direction = PacketDirection.TO_ACCEPTOR)
                public abstract class Probe implements Packet<PacketListener> {

                    @Override
                    public void write(final PacketBuffer buffer) {
                    }

                    @Override
                    public void handle(final PacketListener listener) {
                    }
                }
                """));

        assertThat(compilation.succeeded()).isFalse();
        assertThat(compilation.errorMessages())
                .anyMatch(message -> message.startsWith("AC1014: Abstract class probe.Probe"));
    }

    // ElementKind.ENUM is none of INTERFACE, ANNOTATION_TYPE or ABSTRACT, so a concreteness check
    // written against only those three would accept it, its constants are static and filtered out of
    // membersOf, and the generator would emit new Probe() for a type with no accessible constructor
    // of that shape at all - a file javac refuses on a line the developer never typed.
    @Test
    void anEnumAnnotatedAsAPacketIsRefused(@TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work, new Source("Probe.java", """
                package probe;

                import de.splatgames.aether.connex.api.annotation.PacketType;
                import de.splatgames.aether.connex.api.buffer.PacketBuffer;
                import de.splatgames.aether.connex.api.packet.Packet;
                import de.splatgames.aether.connex.api.packet.PacketListener;
                import de.splatgames.aether.connex.api.protocol.PacketDirection;

                @PacketType(phase = "login", direction = PacketDirection.TO_ACCEPTOR)
                public enum Probe implements Packet<PacketListener> {
                    ONE, TWO;

                    @Override
                    public void write(final PacketBuffer buffer) {
                    }

                    @Override
                    public void handle(final PacketListener listener) {
                    }
                }
                """));

        assertThat(compilation.succeeded()).isFalse();
        assertThat(compilation.errorMessages())
                .as("an enum's constants already exist as fixed instances, which is the same "
                        + "underlying reason an interface or an abstract class is refused, so this "
                        + "reuses AC1014 rather than spending a new code on it")
                .anyMatch(message -> message.startsWith("AC1014: Enum probe.Probe"));
    }

    @Test
    void aTypeThatDoesNotImplementPacketIsRefused(@TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work, new Source("Probe.java", """
                package probe;

                import de.splatgames.aether.connex.api.annotation.PacketType;
                import de.splatgames.aether.connex.api.annotation.Wire;
                import de.splatgames.aether.connex.api.protocol.PacketDirection;

                @PacketType(phase = "login", direction = PacketDirection.TO_ACCEPTOR)
                public record Probe(@Wire(Wire.Encoding.VAR_INT) int protocolVersion) {
                }
                """));

        assertThat(compilation.succeeded()).isFalse();
        assertThat(compilation.errorMessages())
                .as("the runtime already spends AC1006 on a class token that is not a packet, and "
                        + "the catalog's rule is that a processor catching the same mistake reports "
                        + "the same number rather than a second one")
                .anyMatch(message -> message.startsWith("AC1006: probe.Probe is annotated as a "
                        + "packet, but it does not implement "
                        + "de.splatgames.aether.connex.api.packet.Packet."));
    }

    // @PacketType(phase = "") compiles today: an annotation element carries no way to state the
    // checks PhaseId.of applies at the point a generated registration actually calls it, so without
    // this the mistake surfaces as an IllegalArgumentException out of generated code the first time
    // the packet is registered, which is neither ProtocolDefinitionException nor
    // ProtocolViolationException and lands on a line the developer did not write.
    @Test
    void anEmptyPhaseIsRefused(@TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work, new Source("Probe.java", """
                package probe;

                import de.splatgames.aether.connex.api.annotation.PacketType;
                import de.splatgames.aether.connex.api.annotation.Wire;
                import de.splatgames.aether.connex.api.protocol.PacketDirection;

                @PacketType(phase = "", direction = PacketDirection.TO_ACCEPTOR)
                public record Probe(@Wire(Wire.Encoding.VAR_INT) int protocolVersion) {
                }
                """));

        assertThat(compilation.succeeded()).isFalse();
        assertThat(compilation.errorMessages())
                .anyMatch(message -> message.startsWith("AC5006: @PacketType(phase = \"\") on "
                        + "probe.Probe names a phase PhaseId.of refuses"));
    }

    @Test
    void aPhaseContainingWhitespaceIsRefused(@TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work, new Source("Probe.java", """
                package probe;

                import de.splatgames.aether.connex.api.annotation.PacketType;
                import de.splatgames.aether.connex.api.annotation.Wire;
                import de.splatgames.aether.connex.api.protocol.PacketDirection;

                @PacketType(phase = "log in", direction = PacketDirection.TO_ACCEPTOR)
                public record Probe(@Wire(Wire.Encoding.VAR_INT) int protocolVersion) {
                }
                """));

        assertThat(compilation.succeeded()).isFalse();
        assertThat(compilation.errorMessages())
                .anyMatch(message -> message.startsWith("AC5006: @PacketType(phase = \"log in\") on "
                        + "probe.Probe names a phase PhaseId.of refuses"));
    }

    // The refusal quotes the phase back as a Java string literal, so a phase carrying a character a
    // literal cannot hold has to be escaped before it is quoted. A newline is the reachable one
    // here: PhaseId.of refuses it as a control character, which is exactly the case this message is
    // written for, and an unescaped one would break the sentence across two lines in the developer's
    // build log. The escaping is a diagnostic's and not the renderer's, and the two copies do not
    // cover the same characters: nothing can reach this one with a quotation mark or a backslash,
    // because PhaseId.of accepts both and no refusal is reported, and nothing can reach the
    // renderer's copy with a newline, because PhaseId.of refuses that before a file is rendered at
    // all. Each copy therefore carries branches that are dead for its own caller, and each needs the
    // test its own caller can reach.
    @Test
    void aPhaseCarryingANewlineIsRefusedAndQuotedBackAsALiteralRatherThanAsTwoLines(
            @TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work, new Source("Probe.java", """
                package probe;

                import de.splatgames.aether.connex.api.annotation.PacketType;
                import de.splatgames.aether.connex.api.annotation.Wire;
                import de.splatgames.aether.connex.api.protocol.PacketDirection;

                @PacketType(phase = "log\\nin", direction = PacketDirection.TO_ACCEPTOR)
                public record Probe(@Wire(Wire.Encoding.VAR_INT) int protocolVersion) {
                }
                """));

        assertThat(compilation.succeeded()).isFalse();
        assertThat(compilation.errorMessages())
                .anyMatch(message -> message.startsWith("AC5006: @PacketType(phase = \"log\\nin\") "
                        + "on probe.Probe names a phase PhaseId.of refuses"));
        assertThat(compilation.errorMessages())
                .as("an unescaped newline would put the second half of the sentence on a line of "
                        + "its own, where the build log reads it as a message of its own")
                .noneMatch(message -> message.contains("AC5006") && message.contains("\n"));
    }

    // A type-level refusal must not swallow a component-level one on the same type: both mistakes are
    // in the one file the developer is looking at, and this framework collects configuration errors
    // and reports them together rather than costing a second compilation to find the second one.
    @Test
    void aTypeLevelRefusalDoesNotSuppressAComponentLevelRefusalOnTheSameType(
            @TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work, new Source("Probe.java", """
                package probe;

                import de.splatgames.aether.connex.api.annotation.PacketType;
                import de.splatgames.aether.connex.api.annotation.Wire;
                import de.splatgames.aether.connex.api.protocol.PacketDirection;

                @PacketType(phase = "login", direction = PacketDirection.TO_ACCEPTOR)
                public record Probe(@Wire.Text(maxBytes = 0) String username) {
                }
                """));

        assertThat(compilation.succeeded()).isFalse();
        assertThat(compilation.errorMessages())
                .as("Probe does not implement Packet, which is a type-level mistake, and its own "
                        + "component states an unusable maximum, which is a separate mistake on the "
                        + "same type; neither may hide the other")
                .anyMatch(message -> message.startsWith("AC1006: probe.Probe is annotated as a "
                        + "packet, but it does not implement "))
                .anyMatch(message -> message.startsWith("AC5002: @Wire.Text on component username "
                        + "states maxBytes = 0"));
    }
}
