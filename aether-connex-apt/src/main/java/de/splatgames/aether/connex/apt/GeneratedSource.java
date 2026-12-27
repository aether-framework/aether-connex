package de.splatgames.aether.connex.apt;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.annotation.processing.ProcessingEnvironment;
import javax.lang.model.element.TypeElement;
import javax.tools.Diagnostic.Kind;
import javax.tools.FileObject;
import javax.tools.JavaFileObject;
import javax.tools.StandardLocation;
import java.io.IOException;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;

/**
 * Puts a rendered file into the source output, and does nothing when this compilation already
 * compiles exactly that text.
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
 * and its timestamp, so a build that touched one packet does not change another packet's file, and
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
 * <h2>A file on the disk is not a file in the compilation</h2>
 *
 * <p>The write is skipped only when the generated type is already a source of this compilation and
 * its text is what this round would write - the case where the generated folder is also handed to
 * {@code javac} as sources, in which writing again ends with {@code Attempt to recreate a file for
 * type}. A file that is only lying in the source output from an earlier run is written again with
 * the same bytes, which is what hands it to the compiler, and then given back the time it had. Until
 * 0.1.1 such a file was skipped as well, so a second {@code javac} run into the same folder never
 * handed it to the compiler, and every class that used the generated type failed with
 * {@code cannot find symbol}.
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
     * Writes one generated file, unless this compilation already compiles exactly this text under
     * this name.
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
        final String qualified = packageName.isEmpty() ? simpleName : packageName + '.' + simpleName;
        final FileObject unchanged = alreadyWritten(packageName, simpleName, source);
        if (unchanged != null && alreadyASourceOfThisCompilation(qualified)) {
            return;
        }
        final @Nullable FileTime keptTime = unchanged == null ? null : lastModified(unchanged);
        final JavaFileObject created;
        try {
            created = this.environment.getFiler().createSourceFile(qualified, origin);
            try (Writer writer = created.openWriter()) {
                writer.write(source);
            }
        } catch (final IOException failure) {
            this.environment.getMessager().printMessage(Kind.ERROR,
                    "The file generated for " + origin.getQualifiedName() + " could not be written "
                            + "to the source output: " + failure.getMessage(), origin);
            return;
        }
        if (keptTime != null) {
            restoreLastModified(created, keptTime);
        }
    }

    /**
     * Returns when a file was last changed, or {@code null} if that cannot be read.
     *
     * <p>Only a file on the default file system has a time this class can read and set again.
     * Anything else - a file manager of a build tool that keeps sources in memory, say - is simply
     * written, which is correct and only costs the timestamp.
     */
    private static @Nullable FileTime lastModified(final @NotNull FileObject file) {
        try {
            return Files.getLastModifiedTime(Path.of(file.toUri()));
        } catch (final IOException | RuntimeException unreadable) {
            return null;
        }
    }

    /**
     * Puts back the time a file had before it was written again with the same bytes.
     *
     * <p>The file has to be written so that the compiler sees it, but its contents did not change,
     * so a tool that watches timestamps is not told that they did. A time that cannot be set is left
     * as the write made it: that costs a rebuild somewhere downstream and nothing else.
     */
    private static void restoreLastModified(final @NotNull FileObject file, final @NotNull FileTime time) {
        try {
            Files.setLastModifiedTime(Path.of(file.toUri()), time);
        } catch (final IOException | RuntimeException unsettable) {
            // Left as written; see above.
        }
    }

    /**
     * Returns whether the generated type is already compiled from a source file in this compilation.
     *
     * <p>A type the compiler knows from a source file is one it compiles now: it was handed over as
     * a source, or found on the source path. A type it only knows from a class file, or not at all,
     * is not, and its file has to be written so that the compiler sees it. A compiler that cannot
     * say where a type came from is answered as before 0.1.1, by the file in the source output
     * alone.
     *
     * @param qualified the qualified name of the generated type
     * @return whether a source file of this compilation already declares that type
     */
    private boolean alreadyASourceOfThisCompilation(final @NotNull String qualified) {
        final TypeElement existing = this.environment.getElementUtils().getTypeElement(qualified);
        if (existing == null) {
            return false;
        }
        try {
            final JavaFileObject file = this.environment.getElementUtils().getFileObjectOf(existing);
            return file != null && file.getKind() == JavaFileObject.Kind.SOURCE;
        } catch (final UnsupportedOperationException unknown) {
            return true;
        }
    }

    /**
     * Returns the file in the source output if it already holds exactly this text under this name.
     *
     * <p>Every way of failing to find it means the same thing here, which is why they are caught
     * together: a {@link java.io.IOException} for a file that is not there, an
     * {@link java.lang.IllegalArgumentException} for a location this tool does not accept a read on,
     * and an {@link java.lang.UnsupportedOperationException} for a {@code Filer} that does not
     * implement reading back at all. None of them is a reason to refuse the compilation, and each of
     * them means only that the file has to be written.
     *
     * @return the file holding exactly this text, or {@code null} if there is none
     */
    private @Nullable FileObject alreadyWritten(final @NotNull String packageName,
                                      final @NotNull String simpleName,
                                      final @NotNull String source) {
        try {
            final FileObject existing = this.environment.getFiler()
                    .getResource(StandardLocation.SOURCE_OUTPUT, packageName, simpleName + ".java");
            return source.contentEquals(existing.getCharContent(true)) ? existing : null;
        } catch (final IOException | IllegalArgumentException
                       | UnsupportedOperationException absent) {
            return null;
        }
    }
}
