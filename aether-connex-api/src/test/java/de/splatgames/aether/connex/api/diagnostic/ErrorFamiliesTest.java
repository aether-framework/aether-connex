package de.splatgames.aether.connex.api.diagnostic;

import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import org.junit.jupiter.api.Test;

import java.io.Serializable;
import java.util.LinkedHashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The two error families are told apart by type and by nothing else.
 */
class ErrorFamiliesTest {

    @Test
    void theTwoFamiliesShareNoSuperclassBelowThrowableBeyondTheJdksOwn() {
        final Set<Class<?>> shared = superclassesOf(ProtocolDefinitionException.class);
        shared.retainAll(superclassesOf(ProtocolViolationException.class));

        assertThat(shared).containsExactlyInAnyOrder(
                RuntimeException.class, Exception.class, Throwable.class, Object.class);
    }

    @Test
    void theTwoFamiliesShareNoInterfaceBeyondTheJdksOwn() {
        final Set<Class<?>> shared = allInterfacesOf(ProtocolDefinitionException.class);
        shared.retainAll(allInterfacesOf(ProtocolViolationException.class));

        // Throwable itself implements Serializable, so both families share it unavoidably. A
        // marker interface introduced by this codebase and implemented by both - even one that
        // looks like pure plumbing - would show up here too, and is exactly what this test exists
        // to catch: a shared interface lets a caller catch both families in one place, which is
        // what the first done item forbids just as much for an interface as for a superclass.
        assertThat(shared).containsExactly(Serializable.class);
    }

    @Test
    void theInterfaceCheckDetectsASharedMarkerInterfaceIfOneIsEverIntroduced() {
        final Set<Class<?>> shared = allInterfacesOf(FirstFixtureImplementingTheSharedMarker.class);
        shared.retainAll(allInterfacesOf(SecondFixtureImplementingTheSharedMarker.class));

        assertThat(shared).contains(SharedMarker.class);
    }

    @Test
    void bothFamiliesExtendRuntimeExceptionDirectly() {
        assertThat(ProtocolDefinitionException.class.getSuperclass()).isEqualTo(RuntimeException.class);
        assertThat(ProtocolViolationException.class.getSuperclass()).isEqualTo(RuntimeException.class);
    }

    @Test
    void neitherFamilyIsAssignableToTheOther() {
        assertThat(ProtocolDefinitionException.class.isAssignableFrom(ProtocolViolationException.class))
                .isFalse();
        assertThat(ProtocolViolationException.class.isAssignableFrom(ProtocolDefinitionException.class))
                .isFalse();
    }

    @Test
    void aCallerCatchingADefinitionErrorDoesNotCatchAViolation() {
        assertThatThrownBy(ErrorFamiliesTest::raiseAViolation)
                .isInstanceOf(ProtocolViolationException.class)
                .isNotInstanceOf(ProtocolDefinitionException.class)
                .hasMessageContaining("packet id 7");
    }

    @Test
    void aCallerCatchingAViolationDoesNotCatchADefinitionError() {
        assertThatThrownBy(ErrorFamiliesTest::raiseADefinitionError)
                .isInstanceOf(ProtocolDefinitionException.class)
                .isNotInstanceOf(ProtocolViolationException.class)
                .hasMessageContaining("AC4001");
    }

    private static void raiseAViolation() {
        throw new ProtocolViolationException(new DiagnosticCode(4100),
                "A packet arrived in a phase it is not registered in.",
                PhaseId.of("login"), PacketDirection.TO_ACCEPTOR, 7);
    }

    private static void raiseADefinitionError() {
        final CollectedProblems problems = new CollectedProblems();
        problems.report(new DiagnosticCode(4001), "Packet id 7 is registered twice.",
                "Give the second packet a different id.");
        problems.throwIfAny();
    }

    private static Set<Class<?>> superclassesOf(final Class<?> type) {
        final Set<Class<?>> ancestors = new LinkedHashSet<>();
        for (Class<?> ancestor = type.getSuperclass(); ancestor != null; ancestor = ancestor.getSuperclass()) {
            ancestors.add(ancestor);
        }
        return ancestors;
    }

    /**
     * Includes the interfaces implemented only by a superclass: an interface is a supertype exactly as
     * much as a superclass is, and a shared marker would let a caller catch both families in one place.
     */
    private static Set<Class<?>> allInterfacesOf(final Class<?> type) {
        final Set<Class<?>> interfaces = new LinkedHashSet<>();
        for (Class<?> ancestor = type; ancestor != null; ancestor = ancestor.getSuperclass()) {
            collectInterfaces(ancestor, interfaces);
        }
        return interfaces;
    }

    private static void collectInterfaces(final Class<?> type, final Set<Class<?>> interfaces) {
        for (final Class<?> implemented : type.getInterfaces()) {
            if (interfaces.add(implemented)) {
                collectInterfaces(implemented, interfaces);
            }
        }
    }

    /**
     * A marker interface with no members, standing in for the kind of "harmless" shared plumbing a
     * later change might introduce between the two families.
     */
    private interface SharedMarker {
    }

    /**
     * Reaches {@link SharedMarker} only through super-interface recursion, which is the shape two
     * independently evolved families sharing a common ancestor marker would have.
     * {@link SecondFamilyMarker} is its counterpart.
     */
    private interface FirstFamilyMarker extends SharedMarker {
    }

    private interface SecondFamilyMarker extends SharedMarker {
    }

    private static final class FirstFixtureImplementingTheSharedMarker implements FirstFamilyMarker {
    }

    private static final class SecondFixtureImplementingTheSharedMarker implements SecondFamilyMarker {
    }
}
