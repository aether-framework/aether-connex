package de.splatgames.aether.connex.architecture.fixtures;

/**
 * A deliberate violation of {@code noPrintingToStandardStreams}, shaped after the most common way a
 * library ends up printing: calling {@link Throwable#printStackTrace()} rather than writing directly
 * to {@link System#out} or {@link System#err}, neither of which appears as a field access in the
 * calling class.
 */
public final class PrintingFixture {

    private PrintingFixture() {
    }

    public static void printFailure(final Throwable failure) {
        failure.printStackTrace();
    }
}
