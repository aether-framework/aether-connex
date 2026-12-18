package de.splatgames.aether.connex.migration;

import org.jetbrains.annotations.NotNull;

import java.util.Objects;

/**
 * A migrator was asked to migrate in a direction it had already said it could not.
 *
 * <p>Nobody misbehaved and the protocol may be defined perfectly well: the calling application
 * asked one migrator for a move that migrator had already declined through
 * {@link PacketMigrator#supports(MigrationDirection)}, so
 * {@link PacketMigrator#migrate(Object, MigrationDirection)} refuses rather than returning the
 * packet unchanged. This is the one exception that carrier raises.
 *
 * <h2>Why a named type rather than a plain {@code IllegalArgumentException}</h2>
 *
 * <p>{@code migrateSupported(Object, MigrationDirection)} is an implementer's own code, and it can
 * raise {@code IllegalArgumentException} for reasons that have nothing to do with a declined
 * direction - {@code Integer.parseInt}, {@code Enum.valueOf} and a buffer range check all throw the
 * same type for a mistake of their own. A caller that wants to tell "this migrator declines this
 * direction" apart from any of those has, without a named type, nothing to catch but that shared
 * supertype and nothing to check but a message. This type exists so that distinction is a
 * {@code catch} clause rather than a substring search, the same reason
 * {@link de.splatgames.aether.connex.api.diagnostic.PhaseBoundaryRefusedException} is a named
 * subtype of {@code IllegalArgumentException} rather than a sibling family: a caller that already
 * catches {@code IllegalArgumentException} elsewhere keeps working unchanged.
 *
 * <p>This type carries no {@link de.splatgames.aether.connex.api.diagnostic.DiagnosticCode}: the
 * refusal it names is never bad input from a peer, so it has nothing to report to
 * {@code Diagnostics}, and a code declared here without a production reader elsewhere would fail
 * this repository's own catalog-usage check.
 *
 * <h2>Thread safety</h2>
 *
 * <p>Immutable once constructed, like any exception here.
 *
 * {@snippet lang=java :
 * try {
 *     migrator.migrate(packet, MigrationDirection.BACKWARD);
 * } catch (final MigrationDirectionRefusedException refused) {
 *     // This migrator already said supports(BACKWARD) is false; send the packet elsewhere.
 * }
 * }
 *
 * @author Erik Pförtner
 * @see PacketMigrator
 * @since 0.1.0
 */
public final class MigrationDirectionRefusedException extends IllegalArgumentException {

    /**
     * Fixed rather than computed, for the same reason every exception in this framework fixes its
     * own: a stream written by an earlier revision keeps reading across a change that would
     * otherwise move a computed default.
     */
    private static final long serialVersionUID = 1L;

    /**
     * Creates a refusal naming the migrator and the direction it declined.
     *
     * @param message the refusal, as a sentence that already names the direction and the migrator
     * @throws NullPointerException if {@code message} is {@code null}
     */
    public MigrationDirectionRefusedException(final @NotNull String message) {
        super(Objects.requireNonNull(message, "message"));
    }
}
