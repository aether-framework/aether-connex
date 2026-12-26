package de.splatgames.aether.connex.apt;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.Diagnostic;
import javax.tools.JavaFileObject;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static de.splatgames.aether.connex.apt.ProcessorHarness.Compilation;
import static de.splatgames.aether.connex.apt.ProcessorHarness.Source;
import static de.splatgames.aether.connex.apt.ProcessorHarness.compile;
import static de.splatgames.aether.connex.apt.ProcessorHarness.lineOf;
import static org.assertj.core.api.Assertions.assertThat;

// Every shape of interface @ListenerAdapter accepts has to give either an adapter that compiles or a
// numbered refusal at the declaration. Before 0.1.1 a nested interface, an interface that inherits an
// abstract method and a method that returns a value all ended in an error inside the generated file.
class ListenerAdapterShapeTest {

    private static final String IMPORTS = """
            package probe;

            import de.splatgames.aether.connex.api.annotation.ListenerAdapter;
            import de.splatgames.aether.connex.api.packet.PacketListener;

            """;

    @Test
    void anInterfaceNestedInAClassGetsAnAdapterNamedAfterBothThatImplementsTheNestedName(
            @TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work, new Source("Outer.java", IMPORTS + """
                public class Outer {
                    @ListenerAdapter
                    public interface Listening extends PacketListener {
                        void onX(int x);
                    }
                }
                """));

        assertThat(compilation.errorMessages()).isEmpty();
        assertThat(compilation.succeeded()).isTrue();
        assertThat(Files.readString(compilation.generatedFile("Outer_ListeningAdapter"), StandardCharsets.UTF_8))
                .as("the same flattened name a codec of a nested packet gets, implementing the interface "
                        + "by the name a file in its package can resolve")
                .contains("public class Outer_ListeningAdapter implements Outer.Listening")
                .contains("public void onX(final int p0)");
    }

    @Test
    void anInterfaceNestedTwoLevelsDeepIsNamedThroughEveryLevel(@TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work, new Source("Outer.java", IMPORTS + """
                public class Outer {
                    static class Middle {
                        @ListenerAdapter
                        interface Listening extends PacketListener {
                            void onX(int x);
                        }
                    }
                }
                """));

        assertThat(compilation.errorMessages()).isEmpty();
        assertThat(compilation.generatedFile("Outer_Middle_ListeningAdapter")).exists();
    }

    @Test
    void anInheritedAbstractMethodGetsABodyWhetherOrNotItsOwnInterfaceHasAnAdapter(
            @TempDir final Path work) throws Exception {
        for (final String baseAnnotation : List.of("", "@ListenerAdapter")) {
            final Path run = work.resolve(baseAnnotation.isEmpty() ? "plain" : "annotated");
            final Compilation compilation = compile(run,
                    new Source("Base.java", IMPORTS + baseAnnotation + """

                            public interface Base extends PacketListener {
                                void onA(int a);
                            }
                            """),
                    new Source("Listening.java", IMPORTS + """
                            @ListenerAdapter
                            public interface Listening extends Base {
                                void onB(int b);
                            }
                            """));

            assertThat(compilation.errorMessages()).as(run.toString()).isEmpty();
            assertThat(compilation.succeeded()).as(run.toString()).isTrue();
            assertThat(Files.readString(compilation.generatedFile("ListeningAdapter"), StandardCharsets.UTF_8))
                    .as("an adapter is a concrete class, so it implements what the interface inherits too, "
                            + "its own methods first")
                    .containsSubsequence("public void onB(final int p0)", "public void onA(final int p0)");
        }
    }

    @Test
    void anInheritedMethodTakesTheTypeArgumentTheInterfaceGaveItsSuperinterface(
            @TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work,
                new Source("Of.java", IMPORTS + """
                        public interface Of<T> extends PacketListener {
                            void on(T value);
                        }
                        """),
                new Source("Listening.java", IMPORTS + """
                        @ListenerAdapter
                        public interface Listening extends Of<String> {
                        }
                        """));

        assertThat(compilation.errorMessages()).isEmpty();
        assertThat(Files.readString(compilation.generatedFile("ListeningAdapter"), StandardCharsets.UTF_8))
                .contains("public void on(final java.lang.String p0)");
    }

    @Test
    void aMethodMadeDefaultByTheInterfaceAndARedeclaredMethodOfObjectGetNoBody(
            @TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work,
                new Source("Base.java", IMPORTS + """
                        public interface Base extends PacketListener {
                            void onA(int a);

                            void onShared(long value);
                        }
                        """),
                new Source("Other.java", IMPORTS + """
                        public interface Other extends PacketListener {
                            void onShared(long value);
                        }
                        """),
                new Source("Listening.java", IMPORTS + """
                        @ListenerAdapter
                        public interface Listening extends Base, Other {
                            @Override
                            default void onA(final int a) {
                            }

                            @Override
                            String toString();
                        }
                        """));

        assertThat(compilation.errorMessages()).isEmpty();
        assertThat(compilation.succeeded()).isTrue();
        final String adapter = Files.readString(compilation.generatedFile("ListeningAdapter"), StandardCharsets.UTF_8);
        assertThat(adapter)
                .as("a default body is already an answer, and toString is implemented by every class")
                .doesNotContain("onA(")
                .doesNotContain("toString(");
        assertThat(adapter.split("public void onShared\\(", -1))
                .as("two superinterfaces that declare the same method give one body")
                .hasSize(2);
    }

    @Test
    void aMethodThatReturnsAValueIsRefusedAtTheMethodWithItsNumber(@TempDir final Path work) throws Exception {
        final Source listening = new Source("Listening.java", IMPORTS + """
                @ListenerAdapter
                public interface Listening extends PacketListener {
                    void onA(int a);

                    boolean onB(int b);
                }
                """);
        final Compilation compilation = compile(work, listening);

        assertThat(compilation.errors())
                .as("one refusal, at the method, and no error inside a generated file")
                .singleElement()
                .satisfies(error -> {
                    assertThat(error.getMessage(null)).contains("AC5028").contains("onB").contains("boolean");
                    assertThat(error.getLineNumber()).isEqualTo(lineOf(listening, "boolean onB"));
                    assertThat(sourceName(error)).isEqualTo("Listening.java");
                });
        assertThat(compilation.generatedFile("ListeningAdapter")).doesNotExist();
    }

    @Test
    void anInheritedMethodThatReturnsAValueIsRefusedAtTheAnnotatedInterface(
            @TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work,
                new Source("Base.java", IMPORTS + """
                        public interface Base extends PacketListener {
                            int onA(int a);
                        }
                        """),
                new Source("Listening.java", IMPORTS + """
                        @ListenerAdapter
                        public interface Listening extends Base {
                        }
                        """));

        assertThat(compilation.errors())
                .singleElement()
                .satisfies(error -> {
                    assertThat(error.getMessage(null)).contains("AC5028").contains("onA").contains("probe.Base");
                    assertThat(sourceName(error)).isEqualTo("Listening.java");
                });
    }

    @Test
    void aPrivateInterfaceAndOneNestedInAPrivateClassAreRefusedWithTheirNumber(
            @TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work, new Source("Outer.java", IMPORTS + """
                public class Outer {
                    @ListenerAdapter
                    private interface Hidden extends PacketListener {
                        void onX(int x);
                    }

                    private static class Shut {
                        @ListenerAdapter
                        interface Inside extends PacketListener {
                            void onY(int y);
                        }
                    }
                }
                """));

        assertThat(compilation.errorMessages())
                .as("the adapter is a top-level class beside Outer and cannot name either interface")
                .hasSize(2)
                .allSatisfy(message -> assertThat(message).contains("AC5027").contains("package-private"))
                .anySatisfy(message -> assertThat(message).contains("probe.Outer.Hidden is annotated"))
                .anySatisfy(message -> assertThat(message).contains("nested inside probe.Outer.Shut"));
        assertThat(compilation.errorMessages())
                .noneSatisfy(message -> assertThat(message).contains("private access"));
    }

    private static String sourceName(final Diagnostic<? extends JavaFileObject> error) {
        return Path.of(error.getSource().toUri()).getFileName().toString();
    }
}
