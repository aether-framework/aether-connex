package de.splatgames.aether.connex.apt;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static de.splatgames.aether.connex.apt.ProcessorHarness.Compilation;
import static de.splatgames.aether.connex.apt.ProcessorHarness.Source;
import static de.splatgames.aether.connex.apt.ProcessorHarness.compile;
import static org.assertj.core.api.Assertions.assertThat;

class ListenerAdapterTest {

    private static Source listener(final String annotation, final String methods) {
        return new Source("Greetings.java", """
                package probe;

                import de.splatgames.aether.connex.api.annotation.ListenerAdapter;
                import de.splatgames.aether.connex.api.packet.PacketListener;

                %s
                public interface Greetings extends PacketListener {
                %s
                }
                """.formatted(annotation, methods));
    }

    @Test
    void anAdapterIsGeneratedBesideTheInterfaceWithAnEmptyBodyForEveryMethodItDeclares(
            @TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work, listener("@ListenerAdapter",
                "    void onHello(String name);\n\n    void onGoodbye(int reason);"));

        assertThat(compilation.errorMessages()).isEmpty();
        final String adapter = Files.readString(compilation.generatedFile("GreetingsAdapter"),
                StandardCharsets.UTF_8);
        assertThat(adapter)
                .as("one method per method the interface declares, each with a body that does "
                        + "nothing, so a subclass overrides the ones it cares about")
                .contains("public class GreetingsAdapter implements Greetings")
                .contains("public void onHello(final java.lang.String p0)")
                .contains("public void onGoodbye(final int p0)");
        assertThat(adapter)
                .as("and the consequence is repeated on the generated class rather than left on the "
                        + "annotation: a reader who lands here followed a compiler message and is "
                        + "not necessarily the person who asked for the adapter")
                .contains("does not compile");
        assertThat(compilation.succeeded())
                .as("the generated class is compiled by the same task that generated it, so an "
                        + "adapter that does not implement what it claims to fails here")
                .isTrue();
    }

    @Test
    void aMethodAddedToTheInterfaceBreaksAnImplementationAndDoesNotBreakASubclassOfTheAdapter(
            @TempDir final Path work) throws Exception {
        // The whole trade, driven rather than described. The same two consumers are compiled against
        // an interface that has grown a method: the one implementing the interface stops compiling,
        // which is what the interface is for, and the one extending the adapter carries on, which is
        // what the adapter is for and what it costs.
        final Source grown = listener("@ListenerAdapter",
                "    void onHello(String name);\n\n    void onGoodbye(int reason);");
        final Source implementsTheInterface = new Source("Direct.java", """
                package probe;

                public final class Direct implements Greetings {
                    @Override
                    public void onHello(final String name) {
                    }
                }
                """);
        final Source extendsTheAdapter = new Source("Softened.java", """
                package probe;

                public final class Softened extends GreetingsAdapter {
                    @Override
                    public void onHello(final String name) {
                    }
                }
                """);

        final Compilation direct = compile(work.resolve("direct"), grown, implementsTheInterface);
        assertThat(direct.succeeded())
                .as("a packet added to this phase later does not compile against the interface, "
                        + "which is the strictness the interface exists for")
                .isFalse();

        final Compilation softened = compile(work.resolve("softened"), grown, extendsTheAdapter);
        assertThat(softened.errorMessages()).isEmpty();
        assertThat(softened.succeeded())
                .as("and it does compile against the adapter, silently - which is the cost the "
                        + "adapter's own documentation states, and the reason this is a choice a "
                        + "caller makes rather than a default on the interface")
                .isTrue();
    }

    @Test
    void theAnnotationIsRefusedOnAClassRatherThanGeneratingNothingAndSayingNothing(
            @TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work, new Source("NotAnInterface.java", """
                package probe;

                import de.splatgames.aether.connex.api.annotation.ListenerAdapter;

                @ListenerAdapter
                public class NotAnInterface {
                }
                """));

        assertThat(compilation.errorMessages())
                .as("a class already decides which methods it has, so there is nothing to soften; "
                        + "an annotation that does nothing where it was written leaves the developer "
                        + "waiting for a file that never appears")
                .anySatisfy(message -> assertThat(message)
                        .contains("AC5026")
                        .contains("rather than an interface"));
    }
}
