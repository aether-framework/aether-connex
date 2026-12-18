package de.splatgames.aether.connex.core.internal.fixtures;

import java.util.concurrent.Semaphore;

// A deliberate violation of theLookupPathWaitsOnNoSynchronizer. A permit acquired and released
// around a read is the same statement a lock makes, and it lives one package above
// java.util.concurrent.locks, which is all the rule that came before this one ever looked at.
public final class SynchronizerFixture {

    private final Semaphore permit = new Semaphore(1);

    private int reads;

    public int recordARead() throws InterruptedException {
        this.permit.acquire();
        try {
            return ++this.reads;
        } finally {
            this.permit.release();
        }
    }
}
