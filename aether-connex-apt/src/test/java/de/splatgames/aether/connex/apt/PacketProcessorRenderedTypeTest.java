package de.splatgames.aether.connex.apt;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static de.splatgames.aether.connex.apt.ProcessorHarness.Compilation;
import static de.splatgames.aether.connex.apt.ProcessorHarness.Source;
import static de.splatgames.aether.connex.apt.ProcessorHarness.compile;
import static de.splatgames.aether.connex.apt.ProcessorHarness.packet;
import static org.assertj.core.api.Assertions.assertThat;

class PacketProcessorRenderedTypeTest {

    // ProcessorHarness.packet interpolates a component list and a write body and nothing else, so a
    // packet that declares an annotation type of its own has to be written out in full.
    private static final Source PRIVATELY_ANNOTATED = new Source("Guarded.java", """
            package probe;

            import de.splatgames.aether.connex.api.annotation.Element;
            import de.splatgames.aether.connex.api.annotation.PacketType;
            import de.splatgames.aether.connex.api.annotation.Wire;
            import de.splatgames.aether.connex.api.buffer.PacketBuffer;
            import de.splatgames.aether.connex.api.packet.Packet;
            import de.splatgames.aether.connex.api.packet.PacketListener;
            import de.splatgames.aether.connex.api.protocol.PacketDirection;
            import java.lang.annotation.ElementType;
            import java.lang.annotation.Target;
            import java.util.List;

            @PacketType(phase = "login", direction = PacketDirection.TO_ACCEPTOR)
            public record Guarded(@Wire(Wire.Encoding.VAR_INT) @Guarded.Hidden int count,
                    @Element(maxElements = 4, of = Wire.Encoding.VAR_INT)
                    List<@Guarded.Hidden Integer> ids) implements Packet<Guarded.Listener> {

                @Target(ElementType.TYPE_USE)
                private @interface Hidden {
                }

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
    void aTypeAnnotationOnAScalarComponentRendersTheTypeItDenotesRatherThanTheSpelling(
            @TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work, packet(
                "@Wire(Wire.Encoding.VAR_INT) @org.jetbrains.annotations.NotNull Integer count, "
                        + "@Wire(Wire.Encoding.ENUM_ORDINAL) "
                        + "java.time.@org.jetbrains.annotations.NotNull DayOfWeek day"));

        assertThat(compilation.errorMessages()).isEmpty();
        assertThat(compilation.succeeded()).isTrue();
        assertThat(Files.readString(compilation.generatedFile("ProbeCodec"), StandardCharsets.UTF_8))
                .as("the local declares the type the component denotes, and the boxed wrapper the "
                        + "developer chose is part of that type rather than part of the spelling")
                .contains("final java.lang.Integer count = $buffer.readVarInt();")
                .doesNotContain("NotNull")
                .as("the ENUM_ORDINAL position hands renderedTypeOf and enumTypeOf the same "
                        + "TypeMirror, so this pins them agreeing at the same call site rather "
                        + "than the declared type keeping the annotation enumTypeOf already strips")
                .contains("final java.time.DayOfWeek day = $buffer.readEnum(java.time.DayOfWeek.class);");
    }

    @Test
    void aTypeAnnotationOnARepeatedElementRendersTheTypeItDenotesRatherThanTheSpelling(
            @TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work,
                packet("@Element(maxElements = 4, of = Wire.Encoding.VAR_INT) "
                        + "List<@org.jetbrains.annotations.NotNull Integer> ids"));

        assertThat(compilation.errorMessages()).isEmpty();
        assertThat(compilation.succeeded()).isTrue();
        assertThat(Files.readString(compilation.generatedFile("ProbeCodec"), StandardCharsets.UTF_8))
                .as("the element position carries the same defect as the scalar one, so it renders "
                        + "the same way: the element type, not the text it was written with")
                .contains("final java.util.List<java.lang.Integer> ids = new ArrayList<>(")
                .doesNotContain("NotNull");
    }

    @Test
    void aPacketWhoseTypeAnnotationIsPrivateToItselfCompilesTogetherWithTheCodecItGenerates(
            @TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work, PRIVATELY_ANNOTATED);

        assertThat(compilation.errorMessages()).isEmpty();
        assertThat(compilation.succeeded())
                .as("the generated file is compiled by the same javac task that ran the processor, "
                        + "so a codec naming a TYPE_USE annotation only the packet can see - the "
                        + "annotation case this unit closes, not every type private to the packet "
                        + "- fails this compilation with javac's own has private access and no "
                        + "code of ours")
                .isTrue();
        assertThat(compilation.classes().resolve("probe").resolve("GuardedCodec.class"))
                .as("a compilation that generated nothing would also report success, so what is "
                        + "read here is the class file the generated codec was compiled into")
                .exists();
    }

    // The two call sites hand CodecRenderer an erased type, which drops a type argument as well as
    // an annotation. That is safe only because a component whose type still has one never reaches
    // either call site, and these two tests are what keeps it so.
    @Test
    void aScalarComponentWhoseTypeStillCarriesTypeArgumentsIsRefusedBeforeAnythingIsRendered(
            @TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work,
                packet("@Wire(Wire.Encoding.VAR_INT) List<Integer> ids"));

        assertThat(compilation.succeeded()).isFalse();
        assertThat(compilation.errorMessages())
                .anyMatch(message -> message.startsWith("AC5000: @Wire(Wire.Encoding.VAR_INT) on "
                        + "component ids of probe.Probe names PacketBuffer.readVarInt, which "
                        + "produces int and cannot decode the declared type "
                        + "java.util.List<java.lang.Integer>."));
        assertThat(compilation.generatedFile("ProbeCodec"))
                .as("nothing is rendered for a refused component, so no local can lose the type "
                        + "argument the refusal quoted")
                .doesNotExist();
    }

    @Test
    void aRepeatedComponentWhoseElementTypeStillCarriesTypeArgumentsIsRefusedBeforeAnythingIsRendered(
            @TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work,
                packet("@Element(maxElements = 4, of = Wire.Encoding.VAR_INT) "
                        + "List<java.util.Map<String, Integer>> weird"));

        assertThat(compilation.succeeded()).isFalse();
        assertThat(compilation.errorMessages())
                .anyMatch(message -> message.startsWith("AC5003: @Element(of = "
                        + "Wire.Encoding.VAR_INT) on component weird of probe.Probe names a "
                        + "repetition of int, which the declared type java.util.List<java.util.Map<"
                        + "java.lang.String,java.lang.Integer>> is not."));
        assertThat(compilation.generatedFile("ProbeCodec"))
                .as("nothing is rendered for a refused component, so no element type can lose the "
                        + "type arguments the refusal quoted")
                .doesNotExist();
    }

    @Test
    void anAnnotatedScalarNoReadCanProduceIsStillRefusedWithTheSpellingTheDeveloperWrote(
            @TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work, packet(
                "@Wire(Wire.Encoding.VAR_INT) @org.jetbrains.annotations.NotNull String username"));

        assertThat(compilation.succeeded()).isFalse();
        assertThat(compilation.errorMessages())
                .as("what a generated local declares changed; what a refusal quotes did not, "
                        + "because the developer looking for the line they wrote finds it by the "
                        + "text they wrote it with")
                .anyMatch(message -> message.startsWith("AC5000: @Wire(Wire.Encoding.VAR_INT) on "
                        + "component username of probe.Probe names PacketBuffer.readVarInt")
                        && message.contains("java.lang.@org.jetbrains.annotations.NotNull String"));
    }
}
