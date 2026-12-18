package de.splatgames.aether.connex.migration;

import de.splatgames.aether.connex.api.diagnostic.DiagnosticCode;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PacketMigratorTest {

    private static final String OLD_SHAPE = "packet as the older version wrote it";
    private static final String NEW_SHAPE = "packet as the newer version reads it";

    @Test
    void aDirectionTheMigratorDeclinesIsRefusedWithAMessageNamingItAndTheQueryThatWouldHaveToldTheCaller() {
        final ForwardOnlyMigrator migrator = new ForwardOnlyMigrator();

        assertThatThrownBy(() -> migrator.migrate(NEW_SHAPE, MigrationDirection.BACKWARD))
                .isInstanceOf(MigrationDirectionRefusedException.class)
                .hasMessageContaining("BACKWARD")
                .hasMessageContaining("supports(MigrationDirection)");
    }

    @Test
    void aDeclinedDirectionNeverReachesTheMigrationAndNeverHandsThePacketBackUnchanged() {
        final ForwardOnlyMigrator migrator = new ForwardOnlyMigrator();

        assertThatThrownBy(() -> migrator.migrate(NEW_SHAPE, MigrationDirection.BACKWARD))
                .isInstanceOf(MigrationDirectionRefusedException.class)
                .hasMessageContaining("BACKWARD");

        assertThat(migrator.migrationsPerformed())
                .as("a declined direction must not reach the migration, which is the only place a "
                        + "pass-through could be produced")
                .isZero();
    }

    @Test
    void supportsAnsweringDifferentlyAcrossCallsDoesNotLetMigrateFallThroughOnASecondAsk() {
        final FlipFloppingMigrator migrator = new FlipFloppingMigrator();

        assertThatThrownBy(() -> migrator.migrate(NEW_SHAPE, MigrationDirection.BACKWARD))
                .as("migrate asks supportsDirection exactly once and acts on that single answer, "
                        + "which was false here - a second, different answer from a later ask must "
                        + "not let the migration through")
                .isInstanceOf(MigrationDirectionRefusedException.class);

        assertThat(migrator.timesAsked())
                .as("migrate must not ask supportsDirection more than once per call, because a "
                        + "second ask is the only way a change in answer could reach it at all")
                .isOne();
    }

    @Test
    void theMigrationEntryPointIsFinalSoNoSubclassCanReplaceTheRefusalWithAPassThrough()
            throws NoSuchMethodException {
        final Method migrate =
                PacketMigrator.class.getDeclaredMethod("migrate", Object.class, MigrationDirection.class);

        assertThat(Modifier.isFinal(migrate.getModifiers()))
                .as("an overridable migrate is where a guard returning its own argument for an "
                        + "unsupported direction would live")
                .isTrue();
        assertThat(PacketMigrator.class.isInterface())
                .as("a class carries the refusal in a method a subclass cannot replace; an "
                        + "interface can only offer a default one, which any implementation may "
                        + "override with the pass-through")
                .isFalse();
    }

    @Test
    void theCapabilityQueryIsFinalSoNoSubclassCanAnswerDifferentlyThanSupportsDirectionDid()
            throws NoSuchMethodException {
        final Method supports =
                PacketMigrator.class.getDeclaredMethod("supports", MigrationDirection.class);

        assertThat(Modifier.isFinal(supports.getModifiers()))
                .as("supports must not be overridable, or an implementation could answer the "
                        + "public query and supportsDirection differently instead of both routing "
                        + "through the same worker")
                .isTrue();
    }

    @Test
    void aSupportedDirectionReachesTheMigrationAndReturnsWhatItProduced() {
        final ForwardOnlyMigrator migrator = new ForwardOnlyMigrator();

        assertThat(migrator.migrate(OLD_SHAPE, MigrationDirection.FORWARD)).isEqualTo(NEW_SHAPE);
        assertThat(migrator.migrationsPerformed()).isOne();
    }

    @Test
    void inputNoVersionOfThePacketWasEverAllowedToHaveEscapesAsTheViolationTheMigratorRaised() {
        final ViolatingMigrator migrator = new ViolatingMigrator();

        assertThatThrownBy(() -> migrator.migrate(OLD_SHAPE, MigrationDirection.FORWARD))
                .isSameAs(migrator.violation())
                .isInstanceOf(ProtocolViolationException.class)
                .hasMessageContaining("AC6001");
    }

    @Test
    void refusesANullPacketBeforeAskingTheMigratorAnything() {
        final ForwardOnlyMigrator migrator = new ForwardOnlyMigrator();

        assertThatThrownBy(() -> migrator.migrate(null, MigrationDirection.FORWARD))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("packet");

        assertThat(migrator.directionsQueried()).isZero();
    }

    @Test
    void refusesANullDirectionBeforeAskingWhetherItIsSupported() {
        final ForwardOnlyMigrator migrator = new ForwardOnlyMigrator();

        assertThatThrownBy(() -> migrator.migrate(OLD_SHAPE, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("direction");

        assertThat(migrator.directionsQueried()).isZero();
    }

    @Test
    void refusesAMigrationThatReturnsNullForADirectionTheMigratorClaimedToSupport() {
        final NullReturningMigrator migrator = new NullReturningMigrator();

        assertThatThrownBy(() -> migrator.migrate(OLD_SHAPE, MigrationDirection.FORWARD))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("migrateSupported")
                .hasMessageContaining("FORWARD");
    }

    @Test
    void aMigratorThatDescribesItselfIsNamedByThatRatherThanByItsClassInTheRefusal() {
        final SelfDescribingMigrator migrator = new SelfDescribingMigrator();

        assertThatThrownBy(() -> migrator.migrate(OLD_SHAPE, MigrationDirection.BACKWARD))
                .isInstanceOf(MigrationDirectionRefusedException.class)
                .hasMessageContaining(SelfDescribingMigrator.DESCRIPTION)
                .hasMessageNotContaining(SelfDescribingMigrator.class.getName());
    }

    @Test
    void aMigratorThatDescribesItselfIsNamedByThatWhenItsMigrationReturnsNull() {
        final SelfDescribingMigrator migrator = new SelfDescribingMigrator();

        assertThatThrownBy(() -> migrator.migrate(OLD_SHAPE, MigrationDirection.FORWARD))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining(SelfDescribingMigrator.DESCRIPTION)
                .hasMessageContaining("migrateSupported");
    }

    @Test
    void aMigratorThatSaysNothingAboutItselfIsNamedByItsClassAsItAlwaysWas() {
        final ForwardOnlyMigrator migrator = new ForwardOnlyMigrator();

        assertThatThrownBy(() -> migrator.migrate(OLD_SHAPE, MigrationDirection.BACKWARD))
                .isInstanceOf(MigrationDirectionRefusedException.class)
                .hasMessageContaining(ForwardOnlyMigrator.class.getName());
    }

    @Test
    void supportsRefusesANullDirectionRatherThanLeavingItToTheImplementation() {
        final ForwardOnlyMigrator migrator = new ForwardOnlyMigrator();

        assertThatThrownBy(() -> migrator.supports(null))
                .as("the public query documents an NullPointerException for a null direction; "
                        + "final over supportsDirection is what makes that true regardless of what "
                        + "an implementation's own supportsDirection would have done with it")
                .isInstanceOf(NullPointerException.class)
                .hasMessage("direction");

        assertThat(migrator.directionsQueried())
                .as("the null check happens before supportsDirection is ever reached")
                .isZero();
    }

    private static final class ForwardOnlyMigrator extends PacketMigrator<String> {

        private int directionsQueried;
        private int migrationsPerformed;

        @Override
        protected boolean supportsDirection(final @NotNull MigrationDirection direction) {
            this.directionsQueried++;
            return direction == MigrationDirection.FORWARD;
        }

        @Override
        protected @NotNull String migrateSupported(final @NotNull String packet,
                                                   final @NotNull MigrationDirection direction) {
            this.migrationsPerformed++;
            return NEW_SHAPE;
        }

        int directionsQueried() {
            return this.directionsQueried;
        }

        int migrationsPerformed() {
            return this.migrationsPerformed;
        }
    }

    /**
     * A fixture whose {@code supportsDirection} does not describe a fixed capability: it answers
     * {@code false} the first time it is asked about a direction and {@code true} every time after
     * that, which is exactly the shape {@link PacketMigrator#supportsDirection(MigrationDirection)}'s
     * own documentation forbids. It exists only to prove that {@code migrate} asks the question
     * once and acts on that one answer, rather than re-asking and letting a later, different answer
     * decide.
     */
    private static final class FlipFloppingMigrator extends PacketMigrator<String> {

        private final AtomicInteger timesAsked = new AtomicInteger();

        @Override
        protected boolean supportsDirection(final @NotNull MigrationDirection direction) {
            return this.timesAsked.incrementAndGet() > 1;
        }

        @Override
        protected @NotNull String migrateSupported(final @NotNull String packet,
                                                   final @NotNull MigrationDirection direction) {
            return NEW_SHAPE;
        }

        int timesAsked() {
            return this.timesAsked.get();
        }
    }

    private static final class ViolatingMigrator extends PacketMigrator<String> {

        // An invented code rather than a catalogd one: nothing in this module reports a real
        // violation, so nothing here may spend a number out of the catalog.
        private final ProtocolViolationException violation = new ProtocolViolationException(
                new DiagnosticCode(6001), "The packet carries a field no released version of it ever had.");

        @Override
        protected boolean supportsDirection(final @NotNull MigrationDirection direction) {
            return true;
        }

        @Override
        protected @NotNull String migrateSupported(final @NotNull String packet,
                                                   final @NotNull MigrationDirection direction) {
            throw this.violation;
        }

        ProtocolViolationException violation() {
            return this.violation;
        }
    }

    private static final class SelfDescribingMigrator extends PacketMigrator<String> {

        private static final String DESCRIPTION = "The migrator from version 7 to version 8";

        @Override
        protected @NotNull String describe() {
            return DESCRIPTION;
        }

        @Override
        protected boolean supportsDirection(final @NotNull MigrationDirection direction) {
            return direction == MigrationDirection.FORWARD;
        }

        @SuppressWarnings("DataFlowIssue")
        @Override
        protected @NotNull String migrateSupported(final @NotNull String packet,
                                                   final @NotNull MigrationDirection direction) {
            return null;
        }
    }

    private static final class NullReturningMigrator extends PacketMigrator<String> {

        @Override
        protected boolean supportsDirection(final @NotNull MigrationDirection direction) {
            return true;
        }

        @SuppressWarnings("DataFlowIssue")
        @Override
        protected @NotNull String migrateSupported(final @NotNull String packet,
                                                   final @NotNull MigrationDirection direction) {
            return null;
        }
    }
}
