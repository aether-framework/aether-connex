package com.example.slow;

import java.util.concurrent.CountDownLatch;

// Outside de.splatgames.aether.connex on purpose. A blocked-loop report names the first frame
// belonging to neither this framework, nor Netty, nor the platform, so a fixture that blocked from
// inside the framework's own packages would be skipped exactly as the dispatch that called it is,
// and a test written against it could not tell a report that names the application from one that
// names whatever the JDK happened to be doing.
public final class BlockingWork {

    private BlockingWork() {
    }

    // For a test that expects a report: the loop stays blocked until the test has seen it, however long
    // the machine takes. Many short sleeps rather than one wait on the latch, because a sleep is what
    // the reported stack is expected to show.
    public static void holdTheEventLoopUntil(final CountDownLatch released) {
        while (released.getCount() > 0L) {
            try {
                Thread.sleep(20L);
            } catch (final InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    public static void holdTheEventLoopFor(final long millis) {
        final long until = System.currentTimeMillis() + millis;
        long remaining = millis;
        while (remaining > 0L) {
            try {
                Thread.sleep(remaining);
            } catch (final InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            }
            remaining = until - System.currentTimeMillis();
        }
    }
}
