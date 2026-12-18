package de.splatgames.aether.connex.examples.snippet;

import org.jetbrains.annotations.NotNull;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

// WHAT THIS CATCHES AND WHAT IT DOES NOT.
//
// An example in this module is compiled from the literal text of its own {@snippet}, against the
// same classpath the module's own code is built with. That catches a renamed type, a renamed or
// re-signed method, a removed constant and an example that never compiled in the first place - the
// drift a reader only finds by trying to follow the example.
//
// It does not catch an example that compiles and demonstrates the wrong thing. An example that
// calls the right methods in the wrong order, ignores a result that must be acted on, or omits the
// case a peer actually produces, compiles exactly as well as a correct one and passes this check in
// silence. That is not a gap waiting to be closed by a stricter compile: it is the limit of what
// compiling text can say, and the only thing that speaks to it is running the example and asserting
// on what it did - which is what TheHelloExampleSnippetBehavesAsTheMethodDoesTest does for the one
// example in this module whose behavior is worth more than its shape.
//
// The javadoc build says nothing about either. doclint resolves a {@link} and, for a snippet bound
// to a file, checks that the file and region exist; it never compiles or type-checks the Java inside
// a snippet in either form, so a snippet body that is not even parseable passes it.
final class SnippetCompiler {

    static final String CONTEXT_PACKAGE = "de.splatgames.aether.connex.examples.snippet.compiled";

    // What an example may name without declaring it. Every one of these stands for something a
    // caller following the example already has in hand, and a snippet that declares its own local of
    // the same name shadows the field rather than colliding with it. An example naming something
    // that is not here fails to compile, which is the signal to declare it in the example itself -
    // adding a name here instead makes the example shorter than the code a reader would have to
    // write.
    private static final String CONTEXT = """
            package %s;

            import de.splatgames.aether.connex.Connex;
            import de.splatgames.aether.connex.api.buffer.PacketBuffer;
            import de.splatgames.aether.connex.api.codec.Codec;
            import de.splatgames.aether.connex.api.connection.Connection;
            import de.splatgames.aether.connex.api.connection.ListenerFactory;
            import de.splatgames.aether.connex.api.protocol.PacketDirection;
            import de.splatgames.aether.connex.api.protocol.PhaseId;
            import de.splatgames.aether.connex.api.registry.PacketRegistry;
            import de.splatgames.aether.connex.api.registry.Protocol;
            import de.splatgames.aether.connex.examples.hello.HelloExample;
            import de.splatgames.aether.connex.examples.hello.HelloProtocol;
            import de.splatgames.aether.connex.examples.hello.codec.AcceptorBoundHelloCodec;
            import de.splatgames.aether.connex.examples.hello.codec.InitiatorBoundGreetingCodec;
            import de.splatgames.aether.connex.examples.hello.listener.AnsweringHelloListener;
            import de.splatgames.aether.connex.examples.hello.listener.ForwardingGreetingListener;
            import de.splatgames.aether.connex.examples.hello.packet.AcceptorBoundHelloListener;
            import de.splatgames.aether.connex.examples.hello.packet.AcceptorBoundHelloPacket;
            import de.splatgames.aether.connex.examples.hello.packet.InitiatorBoundGreetingListener;
            import de.splatgames.aether.connex.examples.hello.packet.InitiatorBoundGreetingPacket;
            import de.splatgames.aether.connex.examples.roster.RosterEntryListener;
            import de.splatgames.aether.connex.examples.roster.RosterEntryPacket;
            import java.io.IOException;
            import java.net.InetAddress;
            import java.net.InetSocketAddress;
            import java.util.ArrayList;
            import java.util.List;
            import java.util.concurrent.ArrayBlockingQueue;
            import java.util.concurrent.BlockingQueue;
            import java.util.concurrent.TimeUnit;
            import java.util.concurrent.TimeoutException;
            import java.util.function.Consumer;

            public final class %s {

                public static Connection connection;
                public static InetSocketAddress local;
                public static PhaseId login;
                public static Consumer<InitiatorBoundGreetingPacket> onGreeting;
                public static String name;

                public static void example() throws Exception {
            %s
                }
            }
            """;

    private SnippetCompiler() {
    }

    record Compilation(@NotNull String unitName,
                       @NotNull String source,
                       boolean succeeded,
                       @NotNull List<String> errors,
                       @NotNull Path classes) {

        // The compiled unit goes into the report with the errors: the wrapping around an example is
        // what a line number in a diagnostic counts against, and the file it was written to is gone
        // by the time anyone reads the failure.
        @NotNull String report() {
            return String.join(System.lineSeparator(), this.errors)
                    + System.lineSeparator() + this.source;
        }
    }

    static @NotNull Compilation compile(final @NotNull Path work,
                                        final @NotNull String unitName,
                                        final @NotNull String body) throws IOException {
        final JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new IllegalStateException("These checks need a JDK: an example is proven by compiling it.");
        }

        final String source = CONTEXT.formatted(CONTEXT_PACKAGE, unitName, indent(body));
        final Path sources = Files.createDirectories(work.resolve(unitName).resolve("sources"));
        final Path classes = Files.createDirectories(work.resolve(unitName).resolve("classes"));
        final Path file = Files.writeString(sources.resolve(unitName + ".java"), source, StandardCharsets.UTF_8);
        final DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();

        try (StandardJavaFileManager manager =
                     compiler.getStandardFileManager(diagnostics, null, StandardCharsets.UTF_8)) {
            final List<String> options = List.of(
                    "-proc:none",
                    "-encoding", "UTF-8",
                    "-classpath", System.getProperty("java.class.path"),
                    "-d", classes.toString());
            final boolean succeeded = compiler.getTask(null, manager, diagnostics, options, null,
                    manager.getJavaFileObjectsFromPaths(List.of(file))).call();
            final List<String> errors = diagnostics.getDiagnostics().stream()
                    .filter(diagnostic -> diagnostic.getKind() == Diagnostic.Kind.ERROR)
                    .map(diagnostic -> diagnostic.getMessage(null))
                    .toList();
            return new Compilation(unitName, source, succeeded, errors, classes);
        }
    }

    static void run(final @NotNull Compilation compilation,
                    final @NotNull Map<String, Object> context) throws Exception {
        final URL[] classpath = {compilation.classes().toUri().toURL()};
        try (URLClassLoader loader = new URLClassLoader(classpath, SnippetCompiler.class.getClassLoader())) {
            final Class<?> compiled = loader.loadClass(CONTEXT_PACKAGE + "." + compilation.unitName());
            for (final Map.Entry<String, Object> entry : context.entrySet()) {
                compiled.getField(entry.getKey()).set(null, entry.getValue());
            }
            final Method example = compiled.getMethod("example");
            try {
                example.invoke(null);
            } catch (final InvocationTargetException wrapped) {
                final Throwable cause = wrapped.getCause();
                if (cause instanceof Exception exception) {
                    throw exception;
                }
                throw (Error) cause;
            }
        }
    }

    private static @NotNull String indent(final @NotNull String body) {
        final StringBuilder indented = new StringBuilder();
        for (final String line : body.split("\n", -1)) {
            indented.append(line.isEmpty() ? "" : "        " + line).append('\n');
        }
        return indented.toString();
    }
}
