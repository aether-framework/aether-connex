package de.splatgames.aether.connex.apt;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.buffer.Writable;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.DayOfWeek;
import java.util.List;

import static de.splatgames.aether.connex.apt.ProcessorHarness.Compilation;
import static de.splatgames.aether.connex.apt.ProcessorHarness.Source;
import static de.splatgames.aether.connex.apt.ProcessorHarness.compile;
import static de.splatgames.aether.connex.apt.ProcessorHarness.compileWithoutTheProcessor;
import static de.splatgames.aether.connex.apt.ProcessorHarness.generatedFileNames;
import static de.splatgames.aether.connex.apt.ProcessorHarness.packet;
import static org.assertj.core.api.Assertions.assertThat;

class PacketProcessorGenerationTest {

    private static final String COMPONENTS = """
            @Wire.Text(maxBytes = 16) String username,
                    @Wire(Wire.Encoding.VAR_INT) int protocolVersion,
                    @Wire.Bytes(maxLength = 8) byte[] token,
                    @Wire(Wire.Encoding.BOOLEAN) boolean compressed,
                    @Element.Texts(maxElements = 4, maxBytes = 8) List<String> tags,
                    @Element(maxElements = 4, of = Wire.Encoding.VAR_INT) List<Integer> ids""";

    private static final String WRITE_BODY = """
                    buffer.writeString(username());
                    buffer.writeVarInt(protocolVersion());
                    buffer.writeByteArray(token());
                    buffer.writeBoolean(compressed());
                    buffer.writeVarInt(tags().size());
                    for (final String tag : tags()) {
                        buffer.writeString(tag);
                    }
                    buffer.writeVarInt(ids().size());
                    for (final int id : ids()) {
                        buffer.writeVarInt(id);
                    }""";

    @Test
    void theProcessorWritesJavaSourceIntoTheSourceOutputRatherThanBytecodeOfItsOwn(
            @TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work, packet("Probe", COMPONENTS, WRITE_BODY));

        assertThat(compilation.errorMessages()).isEmpty();
        assertThat(compilation.succeeded()).isTrue();
        assertThat(generatedFileNames(compilation.generatedSources()))
                .as("what the processor emits is source a developer can open, keep and stop "
                        + "generating, so nothing but a .java file may appear in the source output")
                .containsExactly("ProbeCodec.java");
    }

    @Test
    void theGeneratedSourceCompilesOnItsOwnWithNoProcessorRunning(@TempDir final Path work)
            throws Exception {
        final Compilation first = compile(work, packet("Probe", COMPONENTS, WRITE_BODY));
        assertThat(first.succeeded()).isTrue();

        final Compilation second = compileWithoutTheProcessor(work,
                work.resolve("sources").resolve("Probe.java"),
                first.generatedFile("ProbeCodec"));

        assertThat(second.errorMessages())
                .as("the generated file is ordinary Java, so a build that has retired the processor "
                        + "and kept the file must still compile")
                .isEmpty();
        assertThat(second.succeeded()).isTrue();
    }

    @Test
    void theGeneratedCodecReadsBackExactlyWhatThePacketWrote(@TempDir final Path work)
            throws Exception {
        final Compilation compilation = compile(work, packet("Probe", COMPONENTS, WRITE_BODY));
        assertThat(compilation.succeeded()).isTrue();

        try (URLClassLoader loader = new URLClassLoader(
                new URL[]{compilation.classes().toUri().toURL()}, getClass().getClassLoader())) {
            final Class<?> packetType = loader.loadClass("probe.Probe");
            final Class<?> codecType = loader.loadClass("probe.ProbeCodec");
            final Object written = packetType.getConstructors()[0].newInstance(
                    "erik", 42, new byte[]{1, 2, 3}, true,
                    List.of("alpha", "beta"), List.of(7, 8, 9));

            final ByteBuf bytes = Unpooled.buffer();
            try {
                final PacketBuffer buffer = PacketBuffer.wrapping(bytes);
                ((Writable) written).write(buffer);
                final Codec<?> codec = (Codec<?>) codecType.getMethod("codec").invoke(null);
                final Object read = codec.decode(buffer);

                assertThat(bytes.readableBytes())
                        .as("a decode that leaves bytes behind has not read the packet the write "
                                + "produced, whatever the values happen to be")
                        .isZero();
                assertThat(packetType.getMethod("username").invoke(read)).isEqualTo("erik");
                assertThat(packetType.getMethod("protocolVersion").invoke(read)).isEqualTo(42);
                assertThat((byte[]) packetType.getMethod("token").invoke(read))
                        .containsExactly(1, 2, 3);
                assertThat(packetType.getMethod("compressed").invoke(read)).isEqualTo(true);
                assertThat(packetType.getMethod("tags").invoke(read))
                        .isEqualTo(List.of("alpha", "beta"));
                assertThat(packetType.getMethod("ids").invoke(read)).isEqualTo(List.of(7, 8, 9));
            } finally {
                bytes.release();
            }
        }
    }

    @Test
    void theGeneratedCodecReadsBackAnEnumConstantAndARepetitionOfThem(@TempDir final Path work)
            throws Exception {
        final Compilation compilation = compile(work, packet("Probe", """
                @Wire(Wire.Encoding.ENUM_ORDINAL) java.time.DayOfWeek day,
                        @Element(maxElements = 4, of = Wire.Encoding.ENUM_ORDINAL)
                        List<java.time.DayOfWeek> week""", """
                        buffer.writeEnum(day());
                        buffer.writeVarInt(week().size());
                        for (final java.time.DayOfWeek other : week()) {
                            buffer.writeEnum(other);
                        }"""));
        assertThat(compilation.errorMessages()).isEmpty();

        try (URLClassLoader loader = new URLClassLoader(
                new URL[]{compilation.classes().toUri().toURL()}, getClass().getClassLoader())) {
            final Class<?> packetType = loader.loadClass("probe.Probe");
            final Class<?> codecType = loader.loadClass("probe.ProbeCodec");
            final Object written = packetType.getConstructors()[0].newInstance(
                    DayOfWeek.FRIDAY, List.of(DayOfWeek.MONDAY, DayOfWeek.SUNDAY));

            final ByteBuf bytes = Unpooled.buffer();
            try {
                final PacketBuffer buffer = PacketBuffer.wrapping(bytes);
                ((Writable) written).write(buffer);
                final Codec<?> codec = (Codec<?>) codecType.getMethod("codec").invoke(null);
                final Object read = codec.decode(buffer);

                assertThat(bytes.readableBytes()).isZero();
                assertThat(packetType.getMethod("day").invoke(read)).isEqualTo(DayOfWeek.FRIDAY);
                assertThat(packetType.getMethod("week").invoke(read))
                        .isEqualTo(List.of(DayOfWeek.MONDAY, DayOfWeek.SUNDAY));
            } finally {
                bytes.release();
            }
        }
    }

    @Test
    void theGeneratedCodecCarriesThePhaseAndDirectionTheDeclarationNamed(@TempDir final Path work)
            throws Exception {
        final Compilation compilation = compile(work, packet("Probe", COMPONENTS, WRITE_BODY));
        assertThat(compilation.succeeded()).isTrue();

        try (URLClassLoader loader = new URLClassLoader(
                new URL[]{compilation.classes().toUri().toURL()}, getClass().getClassLoader())) {
            final Class<?> codecType = loader.loadClass("probe.ProbeCodec");

            assertThat(codecType.getMethod("phase").invoke(null)).isEqualTo(PhaseId.of("login"));
            assertThat(codecType.getMethod("direction").invoke(null))
                    .isEqualTo(PacketDirection.TO_ACCEPTOR);
        }
    }

    // What a processor owns of "incremental" is this: an emitted file that would be byte for byte
    // what is already on disk is not written at all. Whether an unchanged packet reaches the
    // processor in the first place is maven-compiler-plugin's staleness tracking, which no processor
    // decides and this test does not claim to check.
    @Test
    void aSecondRunThatChangesOnePacketLeavesTheOtherPacketsGeneratedFileUntouched(
            @TempDir final Path work) throws Exception {
        final Source first = packet("First", "@Wire.Text(maxBytes = 16) String name", "");
        final Source second = packet("Second", "@Wire(Wire.Encoding.VAR_INT) int count", "");
        final Compilation initial = compile(work, first, second);
        assertThat(initial.succeeded()).isTrue();

        final Path untouched = initial.generatedFile("SecondCodec");
        final String before = Files.readString(untouched, StandardCharsets.UTF_8);
        // A marker in the past rather than the clock's own value, so the assertion cannot pass on a
        // filesystem whose timestamp granularity is coarser than the two compilations are apart.
        final FileTime marker = FileTime.fromMillis(0L);
        Files.setLastModifiedTime(untouched, marker);

        final Compilation rerun = compile(work,
                packet("First", "@Wire.Text(maxBytes = 32) String name", ""), second);
        assertThat(rerun.succeeded()).isTrue();

        assertThat(Files.readString(initial.generatedFile("FirstCodec"), StandardCharsets.UTF_8))
                .as("the packet that changed must have been regenerated, or this test would pass "
                        + "with the whole write path removed; readString(32) is what only an actual "
                        + "rerun can produce, so the assertion checks that spelling and not the "
                        + "$buffer prefix every golden already renders on its own")
                .contains("readString(32)");
        assertThat(Files.getLastModifiedTime(untouched))
                .as("the packet that did not change must not have been rewritten, and a rewrite is "
                        + "visible in the timestamp even when the bytes are identical")
                .isEqualTo(marker);
        assertThat(Files.readString(untouched, StandardCharsets.UTF_8)).isEqualTo(before);
    }
}
