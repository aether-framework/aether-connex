package de.splatgames.aether.connex.core.fixtures;

import de.splatgames.aether.connex.migration.MigrationDirection;

/**
 * A deliberate violation of {@code coreReachesNothingInMigration}, compiled outside the real
 * {@code aether-connex-core} module so that
 * {@link de.splatgames.aether.connex.architecture.ModuleBoundaryFixtureTest} can prove the rule
 * still fires, without giving the engine a real reason to name migration at all.
 *
 * <p>This class is never imported by
 * {@link de.splatgames.aether.connex.architecture.ModuleBoundaryTest} itself: it lives under
 * {@code src/test/java}, which {@code ImportOption.DoNotIncludeTests} filters out of that rule's own
 * import. {@link de.splatgames.aether.connex.architecture.ModuleBoundaryFixtureTest} imports it
 * explicitly.
 */
public final class ReachesMigrationFixture {

    private ReachesMigrationFixture() {
    }

    /**
     * Returns nothing useful; the point of this method is the parameter type.
     *
     * @param direction a migration type the engine must never name
     */
    public static void referencesMigrationType(final MigrationDirection direction) {
        // Body left empty on purpose: the dependency the rule detects is in the signature above.
    }
}
