package de.splatgames.aether.connex.architecture.fixtures.diagnostic;

import de.splatgames.aether.connex.api.diagnostic.DiagnosticCode;

import java.util.List;

// A catalog shaped like Diagnostics, standing in for it so that the self-read exclusion in
// DiagnosticsCatalogUsageTest can be proven against something rather than argued about. It exists
// here rather than as a constant on the real catalog because a code on Diagnostics that nothing
// outside Diagnostics reads is precisely what that rule forbids, so proving the rule there would
// mean permanently breaking it.
//
// The three fields are the three states the rule has to tell apart: read by nobody at all, read only
// by the class that declares it, and read by another class. A rule that reports all three, or none
// of them, is not doing what its name says.
//
// The numbers sit outside every band Diagnostics allocates from, so that a search for a real code
// never lands here.
public final class SelfReadCatalogFixture {

    public static final DiagnosticCode READ_BY_NOBODY = new DiagnosticCode(9990);

    public static final DiagnosticCode READ_ONLY_BY_ITS_OWN_CATALOGUE = new DiagnosticCode(9991);

    public static final DiagnosticCode READ_BY_ANOTHER_CLASS = new DiagnosticCode(9992);

    public static final DiagnosticCode READ_ONLY_BY_A_NESTED_HOLDER = new DiagnosticCode(9993);

    private SelfReadCatalogFixture() {
    }

    // The self-read the exclusion has to see through: a getstatic whose origin is this very class,
    // which is what a catalog holding a list of all its own codes would produce for every one of
    // them at once.
    public static String describeItsOwnCode() {
        return READ_ONLY_BY_ITS_OWN_CATALOGUE.id();
    }

    // A nested class reads a fourth code. Its origin owner is SelfReadCatalogFixture$All, which is
    // not equal to SelfReadCatalogFixture, so an exclusion built on plain equality misses it. This
    // is the exact shape a "List.of(every code)" holder would take if someone nested it inside the
    // real catalog instead of writing it at top level.
    private static final class All {

        static final List<DiagnosticCode> CODES = List.of(READ_ONLY_BY_A_NESTED_HOLDER);
    }
}
