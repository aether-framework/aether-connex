package de.splatgames.aether.connex.core.internal.fixtures;

import java.util.concurrent.locks.ReentrantLock;

// A deliberate violation of theLookupPathTakesNoLock: a frozen structure is published once and read
// without coordination, so a lock on this path is a design change rather than a detail.
public final class LockingFixture {

    private final ReentrantLock lock = new ReentrantLock();

    private int reads;

    public int recordARead() {
        this.lock.lock();
        try {
            return ++this.reads;
        } finally {
            this.lock.unlock();
        }
    }
}
