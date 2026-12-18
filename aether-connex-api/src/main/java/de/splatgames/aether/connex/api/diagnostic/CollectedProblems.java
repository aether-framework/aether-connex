package de.splatgames.aether.connex.api.diagnostic;

import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;

/**
 * Collects the mistakes found while a protocol definition is built, so that they are reported once.
 *
 * <p>Failing on the first of six mistakes means six builds. A definition is checked to the end,
 * every problem is reported here with the code that names it and the line to fix, and
 * {@link #throwIfAny()} raises one {@link ProtocolDefinitionException} carrying all of them.
 *
 * <h2>The location is captured, not supplied</h2>
 *
 * <p>{@link #report(DiagnosticCode, String, String)} walks the stack and records the first frame
 * outside the framework, which is the line the developer wrote. The caller never passes a location
 * in, so it cannot pass the wrong one, and a mistake found three framework methods below the code
 * that made it still points at the code that made it.
 *
 * <p>The cost of that walk is paid once per problem while a definition is being built, which is
 * startup work. Nothing on the per-packet path reports a diagnostic.
 *
 * <h2>There is no empty report</h2>
 *
 * <p>A {@link ProtocolDefinitionException} is not constructed by a caller. It exists only as the
 * thing {@link #throwIfAny()} raises, and that method returns normally when nothing has been
 * reported, so an exception announcing zero problems cannot be built at all.
 *
 * <h2>Thread safety</h2>
 *
 * <p>Not thread safe, and deliberately so. A definition is built on one thread before anything is
 * listening; guarding this would pay for a race that does not happen. Sharing an instance between
 * threads requires external synchronization.
 *
 * {@snippet lang=java :
 * CollectedProblems problems = new CollectedProblems();
 *
 * // A framework unit that has reported this kind of mistake before declares its code once in
 * // Diagnostics and reuses it; this example spells the code out inline so it compiles on its own.
 * DiagnosticCode duplicatePacketId = new DiagnosticCode(1001);
 *
 * if (idsSeen.contains(id)) {
 *     problems.report(duplicatePacketId,
 *             "Packet id " + id + " is registered twice in phase " + phase + ".",
 *             "Give the second packet a different id, or remove one of the two registrations.");
 * }
 *
 * // Every check has run. Now, and only now, does the build fail.
 * problems.throwIfAny();
 * }
 *
 * @author Erik Pförtner
 * @see Diagnostic
 * @see ProtocolDefinitionException
 * @since 0.1.0
 */
public final class CollectedProblems {

    /**
     * Stateless and cached by the JDK for the default options, so holding it costs one field and
     * saves an instance per reported problem.
     */
    private static final StackWalker WALKER = StackWalker.getInstance();

    /**
     * Frames below this prefix are the framework reporting a mistake, never the code that made it.
     */
    private static final String FRAMEWORK_PACKAGE_PREFIX = "de.splatgames.aether.connex";

    /**
     * The framework prefix followed by the package separator, so a match requires a full package
     * component rather than a mere textual prefix: {@code de.splatgames.aether.connexus} must not be
     * mistaken for a framework package just because it starts with the same letters.
     */
    private static final String FRAMEWORK_PACKAGE_PREFIX_DOT = FRAMEWORK_PACKAGE_PREFIX + ".";

    /**
     * The problems reported so far, in the order they were reported, so that a developer reads them in
     * the order they wrote the lines that caused them. Never handed out directly: {@link #problems()}
     * and {@link #throwIfAny()} both copy, because a caller holding this list could add a problem
     * nobody reported or drop one somebody did.
     */
    private final List<Diagnostic> problems = new ArrayList<>();

    /**
     * Creates an empty collector.
     */
    public CollectedProblems() {
        // Nothing to set up: a collector starts with nothing reported.
    }

    /**
     * Records one mistake, capturing the source location of the caller that made it.
     *
     * <p>The location is the first frame on the stack outside the framework's own packages, so it
     * names the developer's line however many framework methods sit between that line and this
     * call. Reporting the same code twice is allowed: two duplicate ids are two problems.
     *
     * @param code        the code naming the kind of mistake, from {@link Diagnostics}
     * @param description what is wrong, as a sentence
     * @param action      what to do instead, as a sentence
     * @throws NullPointerException     if any argument is {@code null}
     * @throws IllegalArgumentException if the description or the action is blank
     */
    public void report(final @NotNull DiagnosticCode code,
                       final @NotNull String description,
                       final @NotNull String action) {
        this.problems.add(new Diagnostic(code, description, action, callerLocation()));
    }

    /**
     * Returns whether nothing has been reported.
     *
     * @return {@code true} if no problem has been reported
     */
    public boolean isEmpty() {
        return this.problems.isEmpty();
    }

    /**
     * Returns how many problems have been reported.
     *
     * @return the number of reported problems, never negative
     */
    public int size() {
        return this.problems.size();
    }

    /**
     * Returns the problems reported so far, in the order they were reported.
     *
     * @return an immutable snapshot of the reported problems, empty if there are none
     */
    public @NotNull List<Diagnostic> problems() {
        return List.copyOf(this.problems);
    }

    /**
     * Raises the collected problems as one exception, or returns normally when there are none.
     *
     * <p>This is the only way a {@link ProtocolDefinitionException} comes into existence, which is
     * what makes an exception reporting zero problems unrepresentable rather than merely unlikely.
     *
     * @throws ProtocolDefinitionException if at least one problem has been reported
     */
    public void throwIfAny() {
        if (this.problems.isEmpty()) {
            return;
        }
        throw new ProtocolDefinitionException(List.copyOf(this.problems));
    }

    /**
     * Returns the first frame outside the framework, which is the code that made the mistake.
     *
     * <p>The filter is by package rather than by a fixed number of frames to skip. A skip count is
     * correct only for the call depth it was written against and goes wrong silently the moment a
     * method is added between the mistake and the report, naming a plausible frame that is not the
     * one the developer has to edit.
     *
     * <p>A frame in {@code java.} is never accepted as the developer's line either. When the framework
     * is entered from a thread it started itself, the first frame below the framework is the JDK's
     * own {@code java.lang.Thread.run}, and reporting that would send the developer to a line they did
     * not write. In that case the deepest framework frame seen is reported instead, which is the
     * framework's own entry point rather than the JDK's. The exclusion stops at {@code java.} on
     * purpose and does not reach for {@code jdk.} or {@code sun.} as well: a package named
     * {@code java.} is reserved and no application can declare one, but {@code jdk.example} or
     * {@code sun.example} are ordinary, legal package names an application is free to use, and
     * excluding either would send the developer to their own caller instead of their own line.
     *
     * @return the first frame whose class is outside both the framework and the JDK, or the deepest
     * framework frame seen when no such frame exists
     */
    private static @NotNull StackTraceElement callerLocation() {
        return WALKER.walk(frames -> {
            StackWalker.StackFrame deepestFrameworkFrame = null;
            for (final StackWalker.StackFrame frame : (Iterable<StackWalker.StackFrame>) frames::iterator) {
                final String className = frame.getClassName();
                if (isFrameworkFrame(className)) {
                    deepestFrameworkFrame = frame;
                    continue;
                }
                if (isJdkInternalFrame(className)) {
                    continue;
                }
                return frame.toStackTraceElement();
            }
            // Reachable only when every frame between this call and the thread's entry point is
            // either the framework or the JDK itself - for example, a framework class run directly
            // on a thread it started. Naming the deepest framework frame is worse than naming the
            // developer's line and better than naming a JDK frame the developer never wrote. This
            // method's own frame is always inside the framework, so the loop has set the variable
            // at least once by the time the walk reaches here. That guarantee depends entirely on this
            // method itself staying a member of a class inside FRAMEWORK_PACKAGE_PREFIX: moving it to
            // a class outside the framework's own packages would make the assertion false and, with
            // assertions off in a production JVM, hand a null StackFrame to this @NotNull method.
            assert deepestFrameworkFrame != null : "this method's own frame is always inside the framework";
            return deepestFrameworkFrame.toStackTraceElement();
        });
    }

    /**
     * Returns whether the given class name is inside the framework's own packages.
     *
     * @param className the fully qualified class name of a stack frame
     * @return {@code true} if the class is the framework package itself or a sub-package of it
     */
    private static boolean isFrameworkFrame(final @NotNull String className) {
        return className.equals(FRAMEWORK_PACKAGE_PREFIX) || className.startsWith(FRAMEWORK_PACKAGE_PREFIX_DOT);
    }

    /**
     * Returns whether the given class name is inside the Java platform itself, which never names the
     * developer's own line even when it is the first frame outside the framework.
     *
     * <p>Only {@code java.} is excluded, never {@code jdk.} or {@code sun.}: the {@code java} package
     * root is reserved by the platform and no application can declare a class in it, but
     * {@code jdk.example} and {@code sun.example} are ordinary package names an application is free
     * to use, and treating either as platform-internal would skip a real caller and report its own
     * caller instead.
     *
     * @param className the fully qualified class name of a stack frame
     * @return {@code true} if the class is in {@code java.}
     */
    private static boolean isJdkInternalFrame(final @NotNull String className) {
        return className.startsWith("java.");
    }
}
