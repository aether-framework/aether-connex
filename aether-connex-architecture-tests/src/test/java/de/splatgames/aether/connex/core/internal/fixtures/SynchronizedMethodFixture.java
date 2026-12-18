package de.splatgames.aether.connex.core.internal.fixtures;

// A deliberate violation of theLookupPathHasNoSynchronizedMethod. The modifier is what the rule
// reads off the class file; the synchronized block the same method could have used instead is the
// shape ArchUnit cannot see at all, and LookupPathTest scans source for that one.
public final class SynchronizedMethodFixture {

    private int reads;

    public synchronized int recordARead() {
        return ++this.reads;
    }
}
