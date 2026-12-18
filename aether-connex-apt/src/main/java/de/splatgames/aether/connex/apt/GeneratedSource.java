package de.splatgames.aether.connex.apt;

import org.jetbrains.annotations.NotNull;

import javax.annotation.processing.ProcessingEnvironment;
import javax.lang.model.element.TypeElement;
import javax.tools.Diagnostic.Kind;
import javax.tools.FileObject;
import javax.tools.StandardLocation;
import java.io.IOException;
import java.io.Writer;

/**
 * Puts a rendered file into the source output, and does nothing when it is already there.
 *
 * <p>Both things this module generates - a packet's codec and a listener's adapter - are written the
 * same way, and the writing is a concern of its own: the renderers produce text and know nothing
 * about a {@link javax.annotation.processing.Filer}, while the processor decides what to refuse and
 * should not also be the place a {@link java.io.Writer} is closed.
 *
 * <h2>What a rewrite costs, and what is done about it</h2>
 *
 * <p>Reading the file back before writing it is the whole of what a processor can do about being run
 * twice. A file whose contents are already byte for byte what this round would write keeps its bytes
 * and its timestamp, so a build that touched one packet does not rewrite another packet's file, and
 * a downstream tool watching timestamps sees nothing happen.
 *
 * <p>That is real and it is also not enough on its own to promise an unchanged file stays untouched,
 * because the promise depends on the file still being there to compare against - which is the build
 * tool's decision rather than this class's. Under {@code maven-compiler-plugin} 3.15.0, the one build
 * this repository actually runs, the plugin empties the source-output directory before every
 * recompile: {@link javax.annotation.processing.Filer#getResource} then finds nothing, the comparison
 * has nothing to match, and every file is written again on every build. A processor cannot compare
 * against a file the tool has already deleted.
 *
 * <h2>Thread safety</h2>
 *
 * <p>An instance holds the environment of one compilation and is safe only on the thread that
 * compilation runs on. It carries no mutable state of its own.
 *
 * @author Erik Pförtner
 * @since 0.1.0
 */
public final class GeneratedSource {

    /**
     * The environment of this compilation, held for its {@code Filer} and its {@code Messager}.
     */
    private final ProcessingEnvironment environment;

    /**
     * Creates the writer for one compilation.
     *
     * @param environment the environment {@code javac} handed the processor
     * @throws NullPointerException if the environment is {@code null}
     */
    public GeneratedSource(final @NotNull ProcessingEnvironment environment) {
        this.environment = environment;
    }

    /**
     * Writes one generated file, unless the source output already holds exactly this text.
     *
     * <p>A failure to write is reported against the origin element as an ordinary compiler error and
     * carries no diagnostic code: it is a broken build directory or a full disk rather than a mistake
     * in a declaration, and this framework's catalog is for mistakes a developer can fix in their
     * own source.
     *
     * @param origin      the element the generated file is made from, handed to the
     *                    {@link javax.annotation.processing.Filer} so incremental tools can tell which
     *                    source produced which file, and used as the place a write failure is reported
     * @param packageName the package the file goes into, empty for the default package
     * @param simpleName  the generated type's own simple name
     * @param source      the whole file, as rendered
     * @throws NullPointerException if any argument is {@code null}
     */
    public void write(final @NotNull TypeElement origin,
                      final @NotNull String packageName,
                      final @NotNull String simpleName,
                      final @NotNull String source) {
        if (alreadyWritten(packageName, simpleName, source)) {
            return;
        }
        final String qualified = packageName.isEmpty() ? simpleName : packageName + '.' + simpleName;
        try (Writer writer = this.environment.getFiler()
                .createSourceFile(qualified, origin).openWriter()) {
            writer.write(source);
        } catch (final IOException failure) {
            this.environment.getMessager().printMessage(Kind.ERROR,
                    "The file generated for " + origin.getQualifiedName() + " could not be written "
                            + "to the source output: " + failure.getMessage(), origin);
        }
    }

    /**
     * Returns whether the source output already holds exactly this text under this name.
     *
     * <p>Every way of failing to find it means the same thing here, which is why they are caught
     * together: a {@link java.io.IOException} for a file that is not there, an
     * {@link java.lang.IllegalArgumentException} for a location this tool does not accept a read on,
     * and an {@link java.lang.UnsupportedOperationException} for a {@code Filer} that does not
     * implement reading back at all. None of them is a reason to refuse the compilation, and each of
     * them means only that the file has to be written.
     */
    private boolean alreadyWritten(final @NotNull String packageName,
                                   final @NotNull String simpleName,
                                   final @NotNull String source) {
        try {
            final FileObject existing = this.environment.getFiler()
                    .getResource(StandardLocation.SOURCE_OUTPUT, packageName, simpleName + ".java");
            return source.contentEquals(existing.getCharContent(true));
        } catch (final IOException | IllegalArgumentException
                       | UnsupportedOperationException absent) {
            return false;
        }
    }
}
