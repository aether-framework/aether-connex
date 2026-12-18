package de.splatgames.aether.connex.architecture;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.EvaluationResult;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Proves that each ArchUnit rule in {@link LookupPathTest} can actually report the shape it was
 * written for, by evaluating it against classes compiled specifically to break it.
 *
 * <p>{@code archRule.failOnEmptyShould} proves a rule's {@code that()} clause matched something in
 * the real codebase. It says nothing about whether the {@code should()} clause can report anything
 * at all, and a rule about a modifier is exactly the kind that passes forever on a codebase that
 * never happens to use it. Five rules in this repository have been found checking nothing, so the
 * question is asked here on every run rather than once by a reviewer.
 *
 * <p>One fixture per rule, never one shared between two. Three of the five rules forbid a
 * dependency, and a single fixture reaching for a lock, a semaphore and an atomic would satisfy all
 * three assertions while two of the three rules named the wrong package - which is the failure this
 * class exists to catch rather than to reproduce.
 *
 * <p>The fixtures sit in the package {@link LookupPathTest} scopes alongside the named path, so the
 * {@code that()} clause matches them, and under {@code src/test/java}, which
 * {@code ImportOption.DoNotIncludeTests} filters out of that rule's own import. This class imports
 * them explicitly.
 */
class LookupPathFixtureTest {

    private static final String FIXTURES = "de.splatgames.aether.connex.core.internal.fixtures";

    @Test
    void theVolatileFieldRuleFiresOnAVolatileFieldOnTheLookupPath() {
        final EvaluationResult result = LookupPathTest.theLookupPathHoldsNoVolatileField
                .allowEmptyShould(true)
                .evaluate(fixtures());

        assertThat(result.hasViolation())
                .as("theLookupPathHoldsNoVolatileField must report a volatile field declared on "
                        + "the lookup path")
                .isTrue();
        assertThat(result.getFailureReport().toString()).contains("VolatileStateFixture.generation");
    }

    @Test
    void theSynchronizedMethodRuleFiresOnASynchronizedMethodOnTheLookupPath() {
        final EvaluationResult result = LookupPathTest.theLookupPathHasNoSynchronizedMethod
                .allowEmptyShould(true)
                .evaluate(fixtures());

        assertThat(result.hasViolation())
                .as("theLookupPathHasNoSynchronizedMethod must report a method carrying the "
                        + "synchronized modifier")
                .isTrue();
        assertThat(result.getFailureReport().toString())
                .contains("SynchronizedMethodFixture.recordARead");
    }

    @Test
    void theLockRuleFiresOnAClassThatHoldsALockOnTheLookupPath() {
        final EvaluationResult result = LookupPathTest.theLookupPathTakesNoLock
                .allowEmptyShould(true)
                .evaluate(fixtures());

        assertThat(result.hasViolation())
                .as("theLookupPathTakesNoLock must report a dependency on "
                        + "java.util.concurrent.locks..")
                .isTrue();
        assertThat(result.getFailureReport().toString()).contains("ReentrantLock");
    }

    @Test
    void theSynchronizerRuleFiresOnASemaphoreHeldAcrossALookup() {
        final EvaluationResult result = LookupPathTest.theLookupPathWaitsOnNoSynchronizer
                .allowEmptyShould(true)
                .evaluate(fixtures());

        assertThat(result.hasViolation())
                .as("theLookupPathWaitsOnNoSynchronizer must report a dependency on the root of "
                        + "java.util.concurrent, which the lock rule never looked at")
                .isTrue();
        assertThat(result.getFailureReport().toString()).contains("Semaphore");
    }

    @Test
    void theAtomicRuleFiresOnAFinalFieldHoldingAnAtomicReference() {
        final EvaluationResult result = LookupPathTest.theLookupPathHoldsNoAtomicState
                .allowEmptyShould(true)
                .evaluate(fixtures());

        assertThat(result.hasViolation())
                .as("theLookupPathHoldsNoAtomicState must report a dependency on "
                        + "java.util.concurrent.atomic.., which carries no VOLATILE access flag "
                        + "for the modifier rule to find")
                .isTrue();
        assertThat(result.getFailureReport().toString()).contains("AtomicReference");
    }

    @Test
    void theVarHandleRuleFiresOnAPlainFieldReadWithVolatileSemantics() {
        final EvaluationResult result = LookupPathTest.theLookupPathReachesForNoVarHandle
                .allowEmptyShould(true)
                .evaluate(fixtures());

        assertThat(result.hasViolation())
                .as("theLookupPathReachesForNoVarHandle must report a dependency on VarHandle, "
                        + "which is the last way a read is made volatile without saying so")
                .isTrue();
        assertThat(result.getFailureReport().toString()).contains("VarHandle");
    }

    @Test
    void everyRuleUnderTestHereIsARuleLookupPathTestDeclares() {
        final List<String> proven = List.of(
                LookupPathTest.theLookupPathHoldsNoVolatileField.getDescription(),
                LookupPathTest.theLookupPathHasNoSynchronizedMethod.getDescription(),
                LookupPathTest.theLookupPathTakesNoLock.getDescription(),
                LookupPathTest.theLookupPathWaitsOnNoSynchronizer.getDescription(),
                LookupPathTest.theLookupPathHoldsNoAtomicState.getDescription(),
                LookupPathTest.theLookupPathReachesForNoVarHandle.getDescription());
        final List<String> declared = Arrays.stream(LookupPathTest.class.getDeclaredFields())
                .filter(field -> ArchRule.class.isAssignableFrom(field.getType()))
                .map(field -> {
                    try {
                        return ((ArchRule) field.get(null)).getDescription();
                    } catch (final IllegalAccessException e) {
                        throw new IllegalStateException("Every rule is a package-visible constant.", e);
                    }
                })
                .toList();

        assertThat(proven)
                .as("a rule added to LookupPathTest without a fixture of its own is a rule nobody "
                        + "has watched fire, which is how five of them came to check nothing")
                .containsExactlyInAnyOrderElementsOf(declared);
    }

    private static JavaClasses fixtures() {
        return new ClassFileImporter().importPackages(FIXTURES);
    }
}
