package de.splatgames.aether.connex.examples.docs.exposed;

import java.util.concurrent.TimeUnit;

/** How many readings one connection can send in a minute. Used by one listener on one thread. */
// @start region="hostile-peer-reading-rate"
public final class ReadingRate {

    private static final int MAX_PER_MINUTE = 60;
    private static final long MINUTE = TimeUnit.MINUTES.toNanos(1);

    private long minuteStarted;
    private int count;

    /** Counts one reading; now is the value of System.nanoTime(). */
    public boolean allows(long now) {
        if (this.count == 0 || now - this.minuteStarted >= MINUTE) {
            this.minuteStarted = now;
            this.count = 0;
        }
        this.count++;
        return this.count <= MAX_PER_MINUTE;
    }
}
// @end
