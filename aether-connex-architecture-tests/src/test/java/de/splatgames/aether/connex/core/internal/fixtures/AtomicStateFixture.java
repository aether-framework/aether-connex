package de.splatgames.aether.connex.core.internal.fixtures;

import java.util.concurrent.atomic.AtomicReference;

// A deliberate violation of theLookupPathHoldsNoAtomicState. The field is final and carries no
// VOLATILE access flag, so both modifier rules pass over it, and every read of what it holds is a
// volatile read all the same - which is the substitution the rule exists to name.
public final class AtomicStateFixture {

    private final AtomicReference<String> current = new AtomicReference<>("login");

    public String read() {
        return this.current.get();
    }
}
