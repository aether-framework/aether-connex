package de.splatgames.aether.connex.apt;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static de.splatgames.aether.connex.apt.ProcessorHarness.Compilation;
import static de.splatgames.aether.connex.apt.ProcessorHarness.compile;
import static de.splatgames.aether.connex.apt.ProcessorHarness.packet;
import static org.assertj.core.api.Assertions.assertThat;

// The generated decode method owns a handful of names of its own: its buffer parameter, and, for
// every repeated component, a count and an index local derived from that component's own name. A
// component a developer names the same as one of those either shadows the local it collides with or
// is read back from itself - a component named buffer once emitted
// "final int buffer = buffer.readVarInt();", and a component named idsCount beside a repeated
// component named ids once emitted a duplicate local declaration - producing a file that does not
// compile, on a line the developer never wrote. Both are refused before the file is ever written.
class PacketProcessorReservedNameTest {

    @Test
    void aComponentNamedTheSameAsTheGeneratedBufferParameterIsRefused(@TempDir final Path work)
            throws Exception {
        final Compilation compilation = compile(work,
                packet("@Wire(Wire.Encoding.VAR_INT) int $buffer"));

        assertThat(compilation.succeeded()).isFalse();
        assertThat(compilation.errorMessages())
                .anyMatch(message -> message.startsWith("AC5005: Component $buffer of probe.Probe "
                        + "is named $buffer"));
    }

    @Test
    void aComponentNamedTheSameAsAnotherRepeatedComponentsDerivedCountLocalIsRefused(
            @TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work, packet("""
                @Element(maxElements = 4, of = Wire.Encoding.VAR_INT) List<Integer> ids,
                        @Wire(Wire.Encoding.VAR_INT) int ids$count"""));

        assertThat(compilation.succeeded()).isFalse();
        assertThat(compilation.errorMessages())
                .as("ids is repeated, so the generator already needs a local named ids$count for its "
                        + "own declared count; a second component claiming that exact name is not "
                        + "reachable at all")
                .anyMatch(message -> message.startsWith("AC5005: Component ids$count of probe.Probe "
                        + "is named ids$count"));
    }

    @Test
    void aComponentNamedTheSameAsAnotherRepeatedComponentsDerivedIndexLocalIsRefused(
            @TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work, packet("""
                @Element(maxElements = 4, of = Wire.Encoding.VAR_INT) List<Integer> ids,
                        @Wire(Wire.Encoding.VAR_INT) int ids$index"""));

        assertThat(compilation.succeeded()).isFalse();
        assertThat(compilation.errorMessages())
                .anyMatch(message -> message.startsWith("AC5005: Component ids$index of probe.Probe "
                        + "is named ids$index"));
    }

    // The rename this row makes is not enough on its own to make a collision unreachable - any string
    // is a valid Java identifier, including the generator's own reserved spellings - which is exactly
    // why the refusal above exists rather than the rename alone being trusted to close this.
    @Test
    void aRepeatedComponentNamedTheSameAsItsOwnDerivedCountLocalDoesNotFalselyRefuseItself(
            @TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work,
                packet("@Element(maxElements = 4, of = Wire.Encoding.VAR_INT) List<Integer> ids"));

        assertThat(compilation.errorMessages()).isEmpty();
        assertThat(compilation.succeeded()).isTrue();
    }
}
