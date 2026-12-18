package de.splatgames.aether.connex.apt;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static de.splatgames.aether.connex.apt.ProcessorHarness.Compilation;
import static de.splatgames.aether.connex.apt.ProcessorHarness.compile;
import static de.splatgames.aether.connex.apt.ProcessorHarness.packet;
import static org.assertj.core.api.Assertions.assertThat;

class PacketProcessorWireTest {

    // The counterpart of
    // UnconstrainedCombinationsTest#aVariableLengthEncodingOnAStringFieldNamesNoMaximumAtAll in
    // aether-connex-api, which compiles the same declaration with -proc:none and shows javac
    // accepting it. This is where the declaration meets a processor and is refused.
    @Test
    void aFixedWidthEncodingOnAStringComponentIsRefused(@TempDir final Path work) throws Exception {
        final Compilation compilation =
                compile(work, packet("@Wire(Wire.Encoding.INT) String username"));

        assertThat(compilation.succeeded()).isFalse();
        assertThat(compilation.errorMessages())
                .anyMatch(message -> message.startsWith("AC5000: @Wire(Wire.Encoding.INT) on "
                        + "component username of probe.Probe names PacketBuffer.readInt, which "
                        + "produces int and cannot decode the declared type java.lang.String."));
    }

    @Test
    void anEnumOrdinalEncodingOnAComponentThatIsNotAnEnumIsRefused(@TempDir final Path work)
            throws Exception {
        final Compilation compilation =
                compile(work, packet("@Wire(Wire.Encoding.ENUM_ORDINAL) String mode"));

        assertThat(compilation.succeeded()).isFalse();
        assertThat(compilation.errorMessages())
                .anyMatch(message -> message.startsWith("AC5000:")
                        && message.contains("produces an enum constant")
                        && message.contains("java.lang.String"));
    }

    // The counterpart of
    // UnconstrainedCombinationsTest#aBoundedStringAnnotationOnAListLeavesTheListsOwnCountUnstated in
    // aether-connex-api, which shows javac accepting the same declaration with no processor running.
    @Test
    void aBoundedStringAnnotationOnAListComponentIsRefused(@TempDir final Path work)
            throws Exception {
        final Compilation compilation =
                compile(work, packet("@Wire.Text(maxBytes = 16) List<String> tags"));

        assertThat(compilation.succeeded()).isFalse();
        assertThat(compilation.errorMessages())
                .as("@Wire.Text names one string, so on a list it bounds each element and leaves "
                        + "the list's own count unstated; the read it names cannot produce the "
                        + "declared type at all")
                .anyMatch(message -> message.startsWith("AC5000: @Wire.Text on component tags of "
                        + "probe.Probe names PacketBuffer.readString(int)")
                        && message.contains("java.util.List<java.lang.String>"));
    }

    @Test
    void aTypeAnnotationOnAStringComponentIsAcceptedAndRendersTheBoundedStringRead(
            @TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work, packet(
                "@Wire.Text(maxBytes = 16) @org.jetbrains.annotations.NotNull String username"));

        assertThat(compilation.errorMessages()).isEmpty();
        assertThat(compilation.succeeded()).isTrue();
        assertThat(Files.readString(compilation.generatedFile("ProbeCodec"), StandardCharsets.UTF_8))
                .as("an annotated component reads exactly as the unannotated one does, because the "
                        + "read a bounded string names does not depend on how the type was spelled")
                .contains("final java.lang.String username = $buffer.readString(16);");
    }

    @Test
    void aStringComponentIsRecognizedAfterAnAnnotationHasChangedWhatItsDeclaredTypeSpells(
            @TempDir final Path work) throws Exception {
        final Compilation spelled = compile(work, "spelled", packet(
                "@Wire.Bytes(maxLength = 16) @org.jetbrains.annotations.NotNull String token"));

        assertThat(spelled.errorMessages())
                .as("a refusal quotes the declared type verbatim, which is how this test reads back "
                        + "the text the annotation gives the component before asserting on the read "
                        + "that accepts it")
                .anyMatch(message ->
                        message.contains("java.lang.@org.jetbrains.annotations.NotNull String"));

        final Compilation accepted = compile(work, "accepted", packet(
                "@Wire.Text(maxBytes = 16) @org.jetbrains.annotations.NotNull String username"));

        assertThat(accepted.errorMessages()).isEmpty();
        assertThat(accepted.succeeded()).isTrue();
    }

    @Test
    void aTypeAnnotationOnAListComponentLeavesTheBoundedStringReadRefused(@TempDir final Path work)
            throws Exception {
        final Compilation compilation = compile(work, packet(
                "@Wire.Text(maxBytes = 16) @org.jetbrains.annotations.NotNull List<String> tags"));

        assertThat(compilation.succeeded()).isFalse();
        assertThat(compilation.errorMessages())
                .as("an annotation does not make a list a string, so the read this component names "
                        + "still cannot produce the declared type, and the refusal quotes the "
                        + "declared type with its annotation still on it")
                .anyMatch(message -> message.startsWith("AC5000: @Wire.Text on component tags of "
                        + "probe.Probe names PacketBuffer.readString(int)")
                        && message.contains("java.util.@org.jetbrains.annotations.NotNull "
                        + "List<java.lang.String>"));
    }

    @Test
    void aBoundedByteArrayAnnotationOnAStringComponentIsRefused(@TempDir final Path work)
            throws Exception {
        final Compilation compilation =
                compile(work, packet("@Wire.Bytes(maxLength = 16) String token"));

        assertThat(compilation.succeeded()).isFalse();
        assertThat(compilation.errorMessages())
                .anyMatch(message -> message.startsWith("AC5000: @Wire.Bytes on component token of "
                        + "probe.Probe names PacketBuffer.readByteArray(int)")
                        && message.contains("java.lang.String"));
    }

    // The counterpart of
    // UnconstrainedCombinationsTest#twoAnnotationsFromThisPackageOnOneFieldNameTwoMutuallyExclusiveReads
    // in aether-connex-api, which shows javac accepting both annotations on one field.
    @Test
    void twoAnnotationsFromTheFamilyOnOneComponentAreRefused(@TempDir final Path work)
            throws Exception {
        final Compilation compilation = compile(work,
                packet("@Wire(Wire.Encoding.INT) @Wire.Text(maxBytes = 16) String username"));

        assertThat(compilation.succeeded()).isFalse();
        assertThat(compilation.errorMessages())
                .anyMatch(message -> message.startsWith("AC5001: Component username of probe.Probe "
                        + "carries @Wire and @Wire.Text, and each of them names a read of its own."));
    }

    // A record component and the field javac synthesizes from it carry the same annotation mirror,
    // so a processor that walks every enclosed element sees one written annotation twice. This is
    // the probe that fails if that ever stops being filtered.
    @Test
    void oneAnnotationOnARecordComponentIsNotMistakenForTwo(@TempDir final Path work)
            throws Exception {
        final Compilation compilation =
                compile(work, packet("@Wire.Text(maxBytes = 16) String username"));

        assertThat(compilation.errorMessages()).isEmpty();
        assertThat(compilation.succeeded()).isTrue();
    }

    @Test
    void aMaxBytesThatIsNotGreaterThanZeroIsRefused(@TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work, packet("@Wire.Text(maxBytes = 0) String name"));

        assertThat(compilation.succeeded()).isFalse();
        assertThat(compilation.errorMessages())
                .anyMatch(message -> message.startsWith("AC5002: @Wire.Text on component name "
                        + "states maxBytes = 0, which is outside the range this read can use: a read "
                        + "refuses a maximum that is not greater than zero."));
    }

    @Test
    void aMaxBytesPastTheReachableVarIntCeilingIsRefused(@TempDir final Path work) throws Exception {
        final Compilation compilation =
                compile(work, packet("@Wire.Text(maxBytes = 2097152) String name"));

        assertThat(compilation.succeeded()).isFalse();
        assertThat(compilation.errorMessages())
                .as("a length prefix arrives as a three-byte variable-length integer, so a maximum "
                        + "above 2097151 is a check that can never fire")
                .anyMatch(message -> message.startsWith("AC5002: @Wire.Text on component name "
                        + "states maxBytes = 2097152")
                        && message.contains("no maximum above 2097151 can ever be reached"));
    }

    @Test
    void aMaxLengthThatIsNegativeIsRefused(@TempDir final Path work) throws Exception {
        final Compilation compilation =
                compile(work, packet("@Wire.Bytes(maxLength = -1) byte[] token"));

        assertThat(compilation.succeeded()).isFalse();
        assertThat(compilation.errorMessages())
                .anyMatch(message -> message.startsWith("AC5002: @Wire.Bytes on component token "
                        + "states maxLength = -1"));
    }

    @Test
    void theLargestReachableMaximumIsAcceptedSoTheRangeCheckIsNotOffByOne(@TempDir final Path work)
            throws Exception {
        final Compilation compilation =
                compile(work, packet("@Wire.Text(maxBytes = 2097151) String name"));

        assertThat(compilation.errorMessages()).isEmpty();
        assertThat(compilation.succeeded()).isTrue();
    }

    // A TYPE_USE annotation immediately before the array's element type. isByteArray is kind-based,
    // never spelling-based, so this must stay accepted the same way the unannotated case is.
    @Test
    void aTypeAnnotationBeforeTheByteComponentTypeLeavesTheByteArrayReadAccepted(
            @TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work, packet(
                "@Wire.Bytes(maxLength = 16) @org.jetbrains.annotations.NotNull byte[] payload"));

        assertThat(compilation.errorMessages()).isEmpty();
        assertThat(compilation.succeeded()).isTrue();
        assertThat(Files.readString(compilation.generatedFile("ProbeCodec"), StandardCharsets.UTF_8))
                .contains("final byte[] payload = $buffer.readByteArray(16);");
    }

    // The other grammar position a TYPE_USE annotation can take on an array type: immediately
    // before the brackets rather than before the element type. Same method, same kind check.
    @Test
    void aTypeAnnotationBeforeTheArrayBracketsLeavesTheByteArrayReadAccepted(
            @TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work, packet(
                "@Wire.Bytes(maxLength = 16) byte @org.jetbrains.annotations.NotNull [] payload"));

        assertThat(compilation.errorMessages()).isEmpty();
        assertThat(compilation.succeeded()).isTrue();
        assertThat(Files.readString(compilation.generatedFile("ProbeCodec"), StandardCharsets.UTF_8))
                .contains("final byte[] payload = $buffer.readByteArray(16);");
    }
}
