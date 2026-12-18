package de.splatgames.aether.connex.core.internal.fixtures;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;

// A deliberate violation of theLookupPathReachesForNoVarHandle. The field is a plain int with no
// modifier on it at all, and the read below is a volatile read: nothing in the class file says so,
// which is exactly why a rule reading access flags cannot be the whole of the check.
public final class VarHandleStateFixture {

    private static final VarHandle GENERATION;

    static {
        try {
            GENERATION = MethodHandles.lookup()
                    .findVarHandle(VarHandleStateFixture.class, "generation", int.class);
        } catch (final NoSuchFieldException | IllegalAccessException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private int generation;

    public int read() {
        return (int) GENERATION.getVolatile(this);
    }
}
