package de.splatgames.aether.connex.api.diagnostic;

/**
 * A framework class entered directly as a thread's {@link Runnable}, so that the frame below it on
 * the stack is the JDK's own {@code java.lang.Thread.run} rather than any code the framework called.
 *
 * <p>This is the shape a location capture that only recognizes the framework's own packages gets
 * wrong: the first frame outside the framework is {@code java.lang.Thread.run}, a JDK frame the
 * developer never wrote, rather than this class's own frame, which is the framework's entry point
 * and the best available answer once no developer frame exists at all.
 */
public final class ThreadEntryReportingFixture implements Runnable {

    private final CollectedProblems problems;

    private final DiagnosticCode code;

    private final String description;

    private final String action;

    private volatile Diagnostic reported;

    public ThreadEntryReportingFixture(final CollectedProblems problems,
                                       final DiagnosticCode code,
                                       final String description,
                                       final String action) {
        this.problems = problems;
        this.code = code;
        this.description = description;
        this.action = action;
    }

    @Override
    public void run() {
        this.problems.report(this.code, this.description, this.action);
        this.reported = this.problems.problems().getLast();
    }

    public Diagnostic reported() {
        return this.reported;
    }
}
