package de.splatgames.aether.connex.apt;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static de.splatgames.aether.connex.apt.ProcessorHarness.Compilation;
import static de.splatgames.aether.connex.apt.ProcessorHarness.compile;
import static de.splatgames.aether.connex.apt.ProcessorHarness.packet;
import static org.assertj.core.api.Assertions.assertThat;

class PacketProcessorElementTest {

    // The counterpart of
    // ComposedBoundTest#aMaxElementsPastTheReachableVarIntCeilingCompilesTodayAndIsRefusedByNothing
    // in aether-connex-api, which compiles the same declaration with -proc:none and shows javac
    // accepting it because an annotation element carries no numeric range.
    @Test
    void aMaximumPastTheReachableVarIntCeilingIsRefused(@TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work, packet(
                "@Element.Texts(maxElements = Integer.MAX_VALUE, maxBytes = Integer.MAX_VALUE) "
                        + "List<String> tags"));

        assertThat(compilation.succeeded()).isFalse();
        assertThat(compilation.errorMessages())
                .as("both levels are past the ceiling and both are reported, because six mistakes "
                        + "found together must not cost six compilations")
                .anyMatch(message -> message.startsWith("AC5002: @Element.Texts on component tags "
                        + "states maxElements = 2147483647"))
                .anyMatch(message -> message.startsWith("AC5002: @Element.Texts on component tags "
                        + "states maxBytes = 2147483647"));
    }

    // The counterpart of
    // ComposedBoundTest#aNegativeMaxElementsAndAZeroMaxBytesCompileTodayAndAreRefusedByNothing in
    // aether-connex-api.
    @Test
    void aNegativeCountMaximumAndAZeroByteMaximumAreBothRefused(@TempDir final Path work)
            throws Exception {
        final Compilation compilation = compile(work,
                packet("@Element.Texts(maxElements = -1, maxBytes = 0) List<String> tags"));

        assertThat(compilation.succeeded()).isFalse();
        assertThat(compilation.errorMessages())
                .anyMatch(message -> message.startsWith("AC5002: @Element.Texts on component tags "
                        + "states maxElements = -1"))
                .anyMatch(message -> message.startsWith("AC5002: @Element.Texts on component tags "
                        + "states maxBytes = 0"));
    }

    // The counterpart of
    // ComposedBoundTest#aLargeMaxElementsOnAValueFieldCompilesTodayWithNoBoundOnWhatItAllocates in
    // aether-connex-api. That test's declaration stays accepted here too, and deliberately: what
    // this row refuses is a maximum outside the range the read can reach, not a maximum whose
    // product with a per-element cost somebody would rather were smaller. Two million elements is
    // inside the ceiling, so the range check has nothing to say about it.
    @Test
    void aMaxElementsInsideTheReachableCeilingIsAccepted(@TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work,
                packet("@Element(maxElements = 2_000_000, of = Wire.Encoding.VAR_INT) "
                        + "List<Integer> ids"));

        assertThat(compilation.errorMessages()).isEmpty();
        assertThat(compilation.succeeded()).isTrue();
        assertThat(Files.readString(compilation.generatedFile("ProbeCodec")))
                .as("the count is still compared against the stated maximum before the list that "
                        + "would hold the elements exists - a three-byte frame claiming this ceiling "
                        + "must not allocate for two million elements it never sent; the list-sizing "
                        + "expression itself is not asserted here, because every golden with a "
                        + "repeated field already renders it byte for byte")
                .contains("if (ids$count > 2000000) {");
    }

    // The runtime counterpart of the structural assertion above - what a three-byte frame claiming
    // this ceiling actually allocates, measured rather than argued - is
    // PacketProcessorElementCapacityCostTest, which names this same declaration back.

    @Test
    void aRepeatedByteArrayCountMaximumThatIsNotGreaterThanZeroIsRefused(@TempDir final Path work)
            throws Exception {
        final Compilation compilation = compile(work,
                packet("@Element.ByteArrays(maxElements = 0, maxLength = 8) List<byte[]> chunks"));

        assertThat(compilation.succeeded()).isFalse();
        assertThat(compilation.errorMessages())
                .anyMatch(message -> message.startsWith("AC5002: @Element.ByteArrays on component "
                        + "chunks states maxElements = 0"));
    }

    @Test
    void aRepeatedValueCountMaximumPastTheCeilingIsRefused(@TempDir final Path work)
            throws Exception {
        final Compilation compilation = compile(work,
                packet("@Element(maxElements = 2097152, of = Wire.Encoding.VAR_INT) "
                        + "List<Integer> ids"));

        assertThat(compilation.succeeded()).isFalse();
        assertThat(compilation.errorMessages())
                .anyMatch(message -> message.startsWith("AC5002: @Element on component ids states "
                        + "maxElements = 2097152"));
    }

    // The counterpart of
    // UnconstrainedCombinationsTest#anElementTextsAnnotationOnAPlainStringFieldClaimsARepetitionTheFieldDoesNotHave
    // in aether-connex-api.
    @Test
    void anElementTextsAnnotationOnAPlainStringComponentIsRefused(@TempDir final Path work)
            throws Exception {
        final Compilation compilation = compile(work,
                packet("@Element.Texts(maxElements = 8, maxBytes = 16) String tag"));

        assertThat(compilation.succeeded()).isFalse();
        assertThat(compilation.errorMessages())
                .anyMatch(message -> message.startsWith("AC5003: @Element.Texts on component tag of "
                        + "probe.Probe names a repetition of java.lang.String, which the declared "
                        + "type java.lang.String is not."));
    }

    // The element type is what a repeated text read is checked against, and it reaches the same
    // comparison the scalar bounded string read uses, so an annotation written there is the second
    // position where a component's spelling could have decided its fate.
    @Test
    void aTypeAnnotationOnTheElementTypeOfARepeatedTextComponentIsAccepted(@TempDir final Path work)
            throws Exception {
        final Compilation compilation = compile(work,
                packet("@Element.Texts(maxElements = 4, maxBytes = 8) "
                        + "List<@org.jetbrains.annotations.NotNull String> tags"));

        assertThat(compilation.errorMessages()).isEmpty();
        assertThat(compilation.succeeded()).isTrue();
        assertThat(Files.readString(compilation.generatedFile("ProbeCodec")))
                .as("each element is read as the bounded string the annotation names, exactly as it "
                        + "is for a list whose element type carries no annotation")
                .contains("tags.add($buffer.readString(8));");
    }

    // The counterpart of
    // ComposedBoundTest#aRepeatedStringAnnotationOnANestedListLeavesTheInnerListsOwnCountUnstated in
    // aether-connex-api. A list of lists is one level deeper than this annotation family reaches, so
    // both stated maximums are real and neither of them is the inner list's own count.
    @Test
    void anElementTextsAnnotationOnAListOfListsIsRefused(@TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work,
                packet("@Element.Texts(maxElements = 8, maxBytes = 16) List<List<String>> pages"));

        assertThat(compilation.succeeded()).isFalse();
        assertThat(compilation.errorMessages())
                .anyMatch(message -> message.startsWith("AC5003: @Element.Texts on component pages "
                        + "of probe.Probe names a repetition of java.lang.String")
                        && message.contains("java.util.List<java.util.List<java.lang.String>>"));
    }

    @Test
    void anElementByteArraysAnnotationOnAListOfStringsIsRefused(@TempDir final Path work)
            throws Exception {
        final Compilation compilation = compile(work,
                packet("@Element.ByteArrays(maxElements = 8, maxLength = 16) List<String> chunks"));

        assertThat(compilation.succeeded()).isFalse();
        assertThat(compilation.errorMessages())
                .anyMatch(message -> message.startsWith("AC5003: @Element.ByteArrays on component "
                        + "chunks of probe.Probe names a repetition of byte[]"));
    }

    @Test
    void anElementWhoseFormCannotProduceTheElementTypeIsRefused(@TempDir final Path work)
            throws Exception {
        final Compilation compilation = compile(work,
                packet("@Element(maxElements = 8, of = Wire.Encoding.VAR_INT) List<String> ids"));

        assertThat(compilation.succeeded()).isFalse();
        assertThat(compilation.errorMessages())
                .anyMatch(message -> message.startsWith("AC5003: @Element(of = "
                        + "Wire.Encoding.VAR_INT) on component ids of probe.Probe names a repetition "
                        + "of int, which the declared type java.util.List<java.lang.String> is not."));
    }

    // The counterpart of
    // UnconstrainedCombinationsTest#twoElementAnnotationsOnOneFieldNameTwoMutuallyExclusiveReads in
    // aether-connex-api.
    @Test
    void twoElementAnnotationsOnOneComponentAreRefused(@TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work, packet("""
                @Element(maxElements = 8, of = Wire.Encoding.VAR_INT)
                        @Element.Texts(maxElements = 8, maxBytes = 16)
                        List<Integer> ids"""));

        assertThat(compilation.succeeded()).isFalse();
        assertThat(compilation.errorMessages())
                .as("neither annotation is validated once two are found: which read wins is the "
                        + "question with no answer, and a range complaint about one of them would "
                        + "send the developer to the wrong line")
                .singleElement()
                .isEqualTo("AC5001: Component ids of probe.Probe carries @Element and "
                        + "@Element.Texts, and each of them names a read of its own. Fix: Keep the "
                        + "one annotation that describes how this component travels and remove the "
                        + "others.");
    }

    @Test
    void aPacketWithAComponentThisProcessorCannotDescribeGetsNoCodecAndNoError(
            @TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work,
                packet("@Wire.Text(maxBytes = 16) String name, java.util.Map<String, String> extra"));

        assertThat(compilation.errorMessages())
                .as("a composed component carries no annotation from this family by design, which "
                        + "is a boundary the family documents rather than a mistake the developer "
                        + "made")
                .isEmpty();
        assertThat(compilation.succeeded()).isTrue();
        assertThat(compilation.generatedFile("ProbeCodec"))
                .as("half a codec would read the remaining components in an order nothing states")
                .doesNotExist();
    }
}
