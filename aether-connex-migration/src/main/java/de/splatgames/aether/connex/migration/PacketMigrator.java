package de.splatgames.aether.connex.migration;

import org.jetbrains.annotations.NotNull;

import java.util.Objects;

/**
 * Rewrites a packet's neutral form from the shape one protocol version speaks into the shape
 * another one speaks.
 *
 * <p>Two operations, asked in this order: whether a direction can be migrated at all, and then the
 * migration itself. A caller that asks the first question honestly never receives a refusal from
 * the second, and a caller that skips it is told what it did rather than handed something that
 * looks like a result.
 *
 * <h2>Why this is a class with a final entry point rather than an interface</h2>
 *
 * <p>{@link #migrate(Object, MigrationDirection)} is {@code final}, and the work an implementation
 * supplies is {@link #migrateSupported(Object, MigrationDirection)}, which is reached only for a
 * direction this migrator has already said it supports. The refusal is therefore written once, in
 * this class, and no subclass can replace it.
 *
 * <p>{@link #supports(MigrationDirection)} is {@code final} for the same reason and is not itself
 * where the answer lives: {@link #supportsDirection(MigrationDirection)} is the one method an
 * implementation supplies, and it is the only place either the public query or {@code migrate}
 * ever asks. A direction this migrator declines through that method can never come back out of
 * {@code migrate} as a pass-through - that much this class enforces mechanically. What it cannot
 * enforce is an implementation whose answer to the same direction changes between calls;
 * {@link #supportsDirection(MigrationDirection)}'s own documentation says it must not, and an
 * implementation that answers {@code true} for a direction it cannot actually perform, then returns
 * its argument unchanged from {@link #migrateSupported(Object, MigrationDirection)}, is the shape
 * this class exists to prevent - it is simply not a shape this class can detect from the outside.
 *
 * <p>{@link #describe()} is the one thing a migrator may say about itself in a message this class
 * writes. Both such messages are built here and neither can be reworded by a subclass; what a
 * subclass may do is name itself by something more useful than its class name, which is fixed per
 * class and therefore says nothing about the instance. The pair of protocol versions a migrator was
 * built for is the usual case, because neither the class name nor {@link MigrationDirection} carries
 * it. {@link #describe()}'s own documentation says what an override that throws does instead of
 * reword or suppress - it is read before either message is built, so throwing there replaces the
 * message with whatever it threw.
 *
 * <h2>What a failure means</h2>
 *
 * <p>Being asked for a direction this migrator declined is not a protocol error of either family.
 * The peer has done nothing, and the protocol may be defined perfectly well - the calling
 * application asked one component for a move that component had already said it could not make, so
 * it is refused with {@link MigrationDirectionRefusedException}, carrying no diagnostic code.
 *
 * <p>Input this migrator cannot make sense of is different: a tree that reached a migrator came off
 * a peer's bytes, so a shape no version of this packet ever had is the peer misbehaving, and an
 * implementation reports it as a
 * {@link de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException} with a code of its
 * own. Whatever either {@link #supportsDirection(MigrationDirection)} or
 * {@link #migrateSupported(Object, MigrationDirection)} throws travels out of {@code migrate}
 * unchanged, this exception included.
 *
 * <p>A mistake in the mapping itself - reading a field an old, legitimate shape never guaranteed -
 * is the third case, and it deliberately has no home here yet. A
 * {@link de.splatgames.aether.connex.api.diagnostic.ProtocolDefinitionException} means a mistake
 * that surfaces when the protocol is built, and nothing in this framework collects migrators or
 * examines a mapping before it is used; the mistake is discoverable only by calling
 * {@code migrate} on a real old packet, which happens after the first byte rather than before it.
 * Until something registers migrators and can check them ahead of use, such a mistake arrives as
 * whatever the mapping code threw, and calling it a definition error would be a label the type's
 * own contract does not support.
 *
 * <h2>The hot path never gets here</h2>
 *
 * <p>A migrator works on a tree-shaped form, which allocates. That is affordable only because a
 * packet whose versions already agree is decoded straight into its target type and never becomes a
 * tree: migration is what a mismatched pair of versions costs, not what every packet costs.
 *
 * <h2>Thread safety</h2>
 *
 * <p>This class promises nothing on behalf of an implementation and holds no state of its own. A
 * migrator is expected to be immutable and callable from any thread, because one migrator serves
 * every connection that needs the version pair it covers.
 *
 * {@snippet lang=java :
 * final class DropsTheRetiredField extends PacketMigrator<Map<String, Object>> {
 *
 *     @Override
 *     protected boolean supportsDirection(MigrationDirection direction) {
 *         return direction == MigrationDirection.FORWARD;
 *     }
 *
 *     @Override
 *     protected Map<String, Object> migrateSupported(Map<String, Object> packet,
 *                                                    MigrationDirection direction) {
 *         Map<String, Object> migrated = new LinkedHashMap<>(packet);
 *         migrated.remove("retiredField");
 *         return migrated;
 *     }
 * }
 *
 * PacketMigrator<Map<String, Object>> migrator = new DropsTheRetiredField();
 *
 * migrator.supports(MigrationDirection.BACKWARD);           // false
 * migrator.migrate(packet, MigrationDirection.FORWARD);     // the packet without the retired field
 * migrator.migrate(packet, MigrationDirection.BACKWARD);    // throws MigrationDirectionRefusedException
 * }
 *
 * @param <T> the neutral form a packet takes while it is being migrated, which this class does not
 *            constrain: nothing here reads a buffer, a field or a version out of it, so a migrator
 *            and whatever hands it a packet agree on that shape between themselves
 * @author Erik Pförtner
 * @see MigrationDirection
 * @see MigrationDirectionRefusedException
 * @since 0.1.0
 */
public abstract class PacketMigrator<T> {

    /**
     * Creates a migrator.
     *
     * <p>There is no state here to initialize. The constructor is {@code protected} because this
     * class exists to be extended and never to be instantiated on its own.
     */
    protected PacketMigrator() {
    }

    /**
     * Returns the phrase that names this migrator in the two messages this class writes about it.
     *
     * <p>Those two messages are the refusal of a direction
     * {@link #supportsDirection(MigrationDirection)} declined, and the {@link NullPointerException}
     * for a migration that returned {@code null} for a direction it claimed. Both are built inside
     * {@link #migrate(Object, MigrationDirection)}, which is {@code final} so that no subclass can
     * reword the fixed wording either message carries, and this method is the only part of either
     * message that an implementation supplies.
     *
     * <p>That does not make either message unsuppressable, and the difference matters to an override
     * that throws. This method is read as the first operand of the concatenation that builds each
     * message, before either exception is constructed, so an override that throws in place of
     * returning replaces the exception {@code migrate} would otherwise have thrown with whatever it
     * threw instead - {@code migrate}'s own documentation lists this among what it may propagate. What
     * {@code final} on {@code migrate} prevents is a subclass reaching the two exceptions themselves
     * and changing what they say or whether they are thrown once control has reached that method; it
     * does not prevent this method from being the reason control never gets there.
     *
     * <p>The default is the runtime class name. That is fixed per class, so it says nothing about
     * the instance - two migrators of one class covering different pairs of protocol versions
     * describe themselves identically. Overriding this is how an instance names what only it knows,
     * and a version pair is the usual case: it is not a parameter of any method here and
     * {@link MigrationDirection} carries no version at all, so the message has no other route to it.
     *
     * <p>The answer is read into a sentence that continues "... declines the migration direction
     * BACKWARD", so it is written as a noun phrase rather than as a sentence of its own, and it
     * ends without punctuation.
     *
     * <p>This is text for whoever reads the message afterwards and never structured state on an
     * exception: a caller tells a refusal from a violation by type, which is the guarantee
     * {@link MigrationDirectionRefusedException} and
     * {@link de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException} being separate
     * types already gives, and no caller should have to parse this to learn anything.
     *
     * <p>Overriding this method is additive only under a condition worth stating where a subclass
     * author reads it: it is additive precisely when the subclass declares no member of its own
     * already named {@code describe}. A subclass that already has one with this exact signature -
     * {@code protected String describe()}, no arguments - silently becomes an override rather than
     * gaining a second, unrelated method of the same name, and one declared {@code private} or with
     * default (package) access fails to compile against this {@code protected} method instead, because
     * Java does not allow narrowing an inherited method's visibility. Neither failure is enforced here;
     * both are the ordinary consequence of adding a method to a class already extending one that has
     * it, and at {@code 0.x} that is accepted rather than guarded against.
     *
     * @return the phrase naming this migrator, never {@code null}
     */
    protected @NotNull String describe() {
        return getClass().getName();
    }

    /**
     * Returns whether this migrator can migrate in the given direction.
     *
     * <p>The answer is expected to be the same every time it is asked for the same direction: it
     * describes what this migrator was written to do, not what it feels able to do right now. A
     * caller asks this before {@link #migrate(Object, MigrationDirection)} and does something else
     * entirely when the answer is {@code false}, because there is nothing to fall back on - the
     * packet as it stands is the shape the other version cannot read.
     *
     * <p>Final over {@link #supportsDirection(MigrationDirection)}, which is the one method an
     * implementation supplies: this method's own job is the null check, so an implementation is
     * never in a position to skip it.
     *
     * @param direction the direction the caller intends to migrate in
     * @return {@code true} if this migrator can migrate in that direction, {@code false} if it
     *         declines it
     * @throws NullPointerException if the direction is {@code null}
     */
    public final boolean supports(final @NotNull MigrationDirection direction) {
        Objects.requireNonNull(direction, "direction");
        return supportsDirection(direction);
    }

    /**
     * Reports whether this migrator can migrate in the given direction.
     *
     * <p>Called with a direction that is never {@code null}, from {@link #supports(MigrationDirection)}
     * and from {@link #migrate(Object, MigrationDirection)} alike - the same method, asked the same
     * way, wherever the question is asked. An implementation answers {@code false} for a direction
     * it cannot actually perform: answering {@code true} here and then returning the argument
     * unchanged from {@link #migrateSupported(Object, MigrationDirection)} is the silent identity
     * transform this whole class exists to prevent, and the one shape nothing here can catch from
     * the outside.
     *
     * @param direction the direction the caller intends to migrate in, never {@code null}
     * @return {@code true} if this migrator can migrate in that direction, {@code false} if it
     *         declines it
     */
    protected abstract boolean supportsDirection(final @NotNull MigrationDirection direction);

    /**
     * Migrates the packet in the given direction, or refuses because this migrator declined that
     * direction.
     *
     * <p>Refuses first and migrates second: {@link #supportsDirection(MigrationDirection)} is asked
     * exactly once, before {@link #migrateSupported(Object, MigrationDirection)} is called, so an
     * implementation only ever sees a direction it said yes to. There is no path through this
     * method that returns the packet it was given for a direction that was declined.
     *
     * <p>The two messages this method builds - the refusal, and the {@link NullPointerException}
     * for a migration that returned {@code null} - name the migrator by whatever {@link #describe()}
     * answers, which defaults to its class name.
     *
     * @param packet    the packet in its neutral form, as the source version wrote it
     * @param direction the direction to migrate in
     * @return the packet in the shape the destination version reads
     * @throws NullPointerException if the packet or the direction is {@code null}, or if the
     *                              migration returns {@code null} for a direction it claimed to
     *                              support
     * @throws MigrationDirectionRefusedException if this migrator declines the direction, which
     *                              the caller could have learned from
     *                              {@link #supports(MigrationDirection)}
     * @throws RuntimeException whatever {@link #supportsDirection(MigrationDirection)},
     *                              {@link #describe()} or
     *                              {@link #migrateSupported(Object, MigrationDirection)} throws,
     *                              unchanged - including
     *                              {@link de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException}
     *                              for a packet shape no version of it was ever allowed to have.
     *                              {@code describe()} is read as the first operand of both messages
     *                              this method builds, before either exception below is constructed,
     *                              so an override that throws there replaces
     *                              {@link MigrationDirectionRefusedException} or the
     *                              {@link NullPointerException} for a null migration with whatever it
     *                              threw instead
     */
    public final @NotNull T migrate(final @NotNull T packet, final @NotNull MigrationDirection direction) {
        Objects.requireNonNull(packet, "packet");
        Objects.requireNonNull(direction, "direction");
        final boolean supported = supportsDirection(direction);
        if (!supported) {
            throw new MigrationDirectionRefusedException(describe()
                    + " declines the migration direction " + direction + ", so it refuses rather than "
                    + "returning the packet unchanged. Ask supports(MigrationDirection) first and send "
                    + "the packet somewhere else when the answer is false.");
        }
        final T migrated = migrateSupported(packet, direction);
        if (migrated == null) {
            throw new NullPointerException(describe() + " returned null from migrateSupported "
                    + "for the direction " + direction + ", which it claims to support. A migration "
                    + "produces a packet or throws.");
        }
        return migrated;
    }

    /**
     * Rewrites the packet in a direction this migrator has already claimed.
     *
     * <p>Called only from {@link #migrate(Object, MigrationDirection)}, only after
     * {@link #supportsDirection(MigrationDirection)} answered {@code true} for the same direction,
     * and only with a packet and a direction that are not {@code null}. An implementation therefore
     * neither re-checks the direction nor has a case for declining one, and returning the packet it
     * was given is a legitimate result here only where the two versions genuinely agree about it.
     *
     * <p>Whether the packet is rewritten in place or copied is the implementation's decision and its
     * documentation's job to state. Nothing here retains the argument or the result.
     *
     * @param packet    the packet in its neutral form, never {@code null}
     * @param direction the direction to migrate in, never {@code null} and always one this migrator
     *                  supports
     * @return the packet in the shape the destination version reads, never {@code null}
     * @throws de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException if the packet is
     *                                  a shape no version of it was ever allowed to have
     */
    protected abstract @NotNull T migrateSupported(final @NotNull T packet,
                                                   final @NotNull MigrationDirection direction);
}
