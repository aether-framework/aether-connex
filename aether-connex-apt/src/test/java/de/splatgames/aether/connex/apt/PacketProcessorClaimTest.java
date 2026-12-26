package de.splatgames.aether.connex.apt;

import de.splatgames.aether.connex.api.annotation.Element;
import de.splatgames.aether.connex.api.annotation.ListenerAdapter;
import de.splatgames.aether.connex.api.annotation.PacketType;
import de.splatgames.aether.connex.api.annotation.Wire;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.annotation.processing.SupportedAnnotationTypes;
import javax.tools.Diagnostic;
import java.lang.annotation.Annotation;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static de.splatgames.aether.connex.apt.ProcessorHarness.Compilation;
import static de.splatgames.aether.connex.apt.ProcessorHarness.Source;
import static de.splatgames.aether.connex.apt.ProcessorHarness.compile;
import static org.assertj.core.api.Assertions.assertThat;

// A build that compiles with -Xlint:all -Werror and has this processor on its processor path has to
// succeed. Before 0.1.1 javac warned that no processor claimed @PacketType, @ListenerAdapter and the
// component annotations, and -Werror turned that warning into a failed build.
class PacketProcessorClaimTest {

    @Test
    void aPacketUsingEveryAnnotationAndAnAdapterCompileWithAllLintWarningsAsErrors(
            @TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work, "sources", List.of("-Xlint:all", "-Werror"),
                new Source("Everything.java", """
                        package probe;

                        import de.splatgames.aether.connex.api.annotation.Element;
                        import de.splatgames.aether.connex.api.annotation.ListenerAdapter;
                        import de.splatgames.aether.connex.api.annotation.PacketType;
                        import de.splatgames.aether.connex.api.annotation.Wire;
                        import de.splatgames.aether.connex.api.buffer.PacketBuffer;
                        import de.splatgames.aether.connex.api.packet.Packet;
                        import de.splatgames.aether.connex.api.packet.PacketListener;
                        import de.splatgames.aether.connex.api.protocol.PacketDirection;
                        import java.util.List;

                        @PacketType(phase = "login", direction = PacketDirection.TO_ACCEPTOR)
                        public record Everything(
                                @Wire(Wire.Encoding.VAR_INT) int number,
                                @Wire.Text(maxBytes = 16) String text,
                                @Wire.Bytes(maxLength = 16) byte[] bytes,
                                @Element(maxElements = 4, of = Wire.Encoding.INT) List<Integer> numbers,
                                @Element.Texts(maxElements = 4, maxBytes = 16) List<String> texts,
                                @Element.ByteArrays(maxElements = 4, maxLength = 16) List<byte[]> arrays)
                                implements Packet<Everything.Listener> {

                            @ListenerAdapter
                            public interface Listener extends PacketListener {
                                void onEverything(Everything packet);
                            }

                            @Override
                            public void write(final PacketBuffer buffer) {
                            }

                            @Override
                            public void handle(final Listener listener) {
                                listener.onEverything(this);
                            }
                        }
                        """));

        assertThat(compilation.diagnostics())
                .as("no warning at all, and in particular none that no processor claimed these annotations")
                .noneSatisfy(diagnostic -> assertThat(diagnostic.getKind())
                        .isIn(Diagnostic.Kind.WARNING, Diagnostic.Kind.MANDATORY_WARNING, Diagnostic.Kind.ERROR));
        assertThat(compilation.succeeded()).isTrue();
        assertThat(compilation.generatedFile("Everything_ListenerAdapter")).exists();
    }

    @Test
    void everyAnnotationOfTheAnnotationPackageIsNamedAsSupported() {
        final List<String> supported =
                List.of(PacketProcessor.class.getAnnotation(SupportedAnnotationTypes.class).value());
        final List<Class<? extends Annotation>> annotations = List.of(PacketType.class, ListenerAdapter.class,
                Wire.class, Wire.Text.class, Wire.Bytes.class,
                Element.class, Element.Texts.class, Element.ByteArrays.class);

        assertThat(supported)
                .containsExactlyInAnyOrderElementsOf(annotations.stream().map(Class::getCanonicalName).toList());
        assertThat(Stream.of(PacketType.class, Wire.class, Element.class, ListenerAdapter.class)
                .flatMap(type -> Stream.concat(Stream.of(type), Stream.of(type.getDeclaredClasses())))
                .filter(Class::isAnnotation)
                .map(Class::getCanonicalName))
                .as("a nested annotation added to the package later has to be added to the processor too")
                .allSatisfy(name -> assertThat(supported).contains(name));
    }
}
