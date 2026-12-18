package com.example.slow;

// A backlog of short tasks that keeps moving through the application's own frames, which is what a
// loop draining an ordinary queue looks like from outside and what a single stack sample cannot tell
// from a handler that has stopped. Which step is running is decided by the clock rather than by a
// task count. A step is a quarter of the deadline while the detector samples every half of one, so
// two consecutive samples are two steps apart and never the seven that would land on the same one -
// which is what makes this fixture's answer the same on a loaded machine as on an idle one, where a
// step as long as the sampling interval would depend on which side of a boundary each sample fell.
// Each step holds its own sleep rather than calling a shared one, because the frame a report names
// is the deepest of this class's own and a shared helper would make every step look identical.
//
// Outside de.splatgames.aether.connex for the reason BlockingWork is.
public final class MovingBlockage {

    private static final int STEPS = 7;

    private MovingBlockage() {
    }

    public static void workForOneStep(final long startedAtMillis, final long stepMillis, final long workMillis) {
        final long elapsed = System.currentTimeMillis() - startedAtMillis;
        switch ((int) ((elapsed / stepMillis) % STEPS)) {
            case 0 -> readingTheRequest(workMillis);
            case 1 -> checkingThePermission(workMillis);
            case 2 -> loadingTheProfile(workMillis);
            case 3 -> renderingTheAnswer(workMillis);
            case 4 -> writingTheAnswer(workMillis);
            case 5 -> recordingTheOutcome(workMillis);
            default -> clearingUpAfterwards(workMillis);
        }
    }

    private static void readingTheRequest(final long millis) {
        try {
            Thread.sleep(millis);
        } catch (final InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static void checkingThePermission(final long millis) {
        try {
            Thread.sleep(millis);
        } catch (final InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static void loadingTheProfile(final long millis) {
        try {
            Thread.sleep(millis);
        } catch (final InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static void renderingTheAnswer(final long millis) {
        try {
            Thread.sleep(millis);
        } catch (final InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static void writingTheAnswer(final long millis) {
        try {
            Thread.sleep(millis);
        } catch (final InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static void recordingTheOutcome(final long millis) {
        try {
            Thread.sleep(millis);
        } catch (final InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static void clearingUpAfterwards(final long millis) {
        try {
            Thread.sleep(millis);
        } catch (final InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
