package de.splatgames.aether.connex.migration.datafixers;

import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.migration.MigrationDirection;
import de.splatgames.aether.connex.migration.PacketMigrator;
import de.splatgames.aether.connex.migration.PacketTree;
import de.splatgames.aether.datafixers.api.DataVersion;
import de.splatgames.aether.datafixers.api.TypeReference;
import de.splatgames.aether.datafixers.api.dynamic.Dynamic;
import de.splatgames.aether.datafixers.api.dynamic.DynamicOps;
import de.splatgames.aether.datafixers.api.exception.DataFixerException;
import de.splatgames.aether.datafixers.api.fix.DataFixer;
import de.splatgames.aether.datafixers.api.result.DataResult;
import de.splatgames.aether.datafixers.api.util.Pair;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * Migrates a packet's neutral tree form forward across a pair of protocol versions by running an
 * Aether Datafixers {@code DataFixer} over it.
 *
 * <p>This is one dialect of the migration SPI and lives in its own artifact, so an application that
 * migrates nothing never sees the library at all. The migrator holds four things, all fixed at
 * construction: the fixer that owns the registered fixes, the {@code TypeReference} naming which
 * packet's fixes to run, and the two versions it migrates between. None of those is a parameter of
 * {@link de.splatgames.aether.connex.migration.PacketMigrator#migrate(Object,
 * de.splatgames.aether.connex.migration.MigrationDirection)}, so one migrator covers exactly one
 * version pair and an application holds one per pair it supports.
 *
 * <h2>Forward only, and it says so before it is asked to migrate</h2>
 *
 * <p>{@link de.splatgames.aether.connex.migration.MigrationDirection#BACKWARD} is declined by
 * {@code supportsDirection}, so it is refused by the SPI before any fix runs. The library would
 * refuse it too - a {@code DataFixer} rejects a target version below its source - but relying on
 * that would mean claiming a direction and then failing inside the migration, which is the
 * disguised refusal {@code PacketMigrator} exists to prevent. The refusal names this migrator's
 * version pair, because a class name cannot: two migrators of this class covering different pairs
 * are the ordinary case.
 *
 * <h2>What the dialect can express, and what it cannot</h2>
 *
 * <p>A fix reaches the tree through {@code Dynamic}, which routes every operation through a
 * {@code DynamicOps} written over
 * {@link de.splatgames.aether.connex.migration.PacketTree}. Three of that interface's shapes have no
 * counterpart in the tree, and each is refused where it is called rather than approximated:
 *
 * <ul>
 *   <li><b>A synthesised {@code int}, {@code long}, {@code String} or {@code Number}.</b>
 *       {@code createInt}, {@code createLong}, {@code createString} and {@code createNumeric} carry
 *       no wire form and no maximum, and the tree exists precisely because a decoded {@code int}
 *       writes different bytes as a fixed-width, a variable-length or a zig-zag field, and because
 *       a string's maximum is what bounds the allocation the peer's length prefix drives. A fix
 *       that renames, removes or moves an existing field never calls these - the leaf it moves
 *       carries its own form and maximum with it - so what is refused is inventing a field value
 *       out of nothing. Build such a leaf as a {@code PacketTree.Int32}, {@code Int64} or
 *       {@code Text} directly, naming the form or the maximum the destination version declares, and
 *       set it with {@code Dynamic#set(String, Dynamic)}. {@code createBoolean}, {@code createByte},
 *       {@code createShort}, {@code createFloat} and {@code createDouble} are supported, because for
 *       those the Java type settles the wire form and there is no maximum to lose.</li>
 *   <li><b>A list.</b> The tree has no list node: a count-prefixed sequence is a variable-length
 *       integer leaf naming the count followed by that many children of one group, which is a shape
 *       built from nodes that already exist. So {@code isList} answers {@code false} for every node,
 *       {@code getList} and {@code mergeToList} report an error, and {@code emptyList} and
 *       {@code createList} refuse. A fix over a sequence reads and rewrites the count leaf and the
 *       children as the ordinary fields they are.</li>
 *   <li><b>A field name as a value.</b> A name is never written and never read - order is what the
 *       wire has - so no node stands for one, and {@code createMap}, {@code getMapEntries} and the
 *       three-argument {@code mergeToMap} have no way to spell a key. Address a field by its name
 *       through {@code Dynamic#get(String)}, {@code #set(String, Dynamic)} and
 *       {@code #remove(String)}, which is what the library's own rename, remove and set rules
 *       use.</li>
 * </ul>
 *
 * <p>Setting a field that is already in a group replaces it where it stands, because order is what
 * reaches the wire; setting one that is not appends it. A fix that needs a new field somewhere other
 * than the end removes the fields after it and sets them again in the order the destination version
 * declares.
 *
 * <p>Two things a fix can move but never inspect. {@code Dynamic#asInt()} on a
 * {@link de.splatgames.aether.connex.migration.PacketTree.Int64} silently truncates - it is the
 * library's own {@code asNumber().map(Number::intValue)}, and nothing this dialect implements can
 * change what that does once the leaf has honestly answered {@code isNumber()} true. And
 * {@link de.splatgames.aether.connex.migration.PacketTree.Bytes} and
 * {@link de.splatgames.aether.connex.migration.PacketTree.EnumConstant} answer every {@code isX()}
 * question {@code false} and carry no reader of their own in {@code DynamicOps}, so a fix can rename,
 * remove or move either leaf but can never look inside one.
 *
 * <h2>What a failure means</h2>
 *
 * <p>Migrating in a direction this migrator declined raises
 * {@link de.splatgames.aether.connex.migration.MigrationDirectionRefusedException}, which carries no
 * diagnostic code and is the caller's mistake rather than either kind of protocol error.
 *
 * <p>A tree that nests deeper than the tree form permits is a
 * {@link de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException} carrying
 * {@code AC6000}, raised by the group being built rather than by anything here: a fix that maps a
 * peer-supplied shape onto nested groups one level at a time makes the depth a property of the bytes
 * the peer sent. {@code Dynamic#set(String, Dynamic)} is the route to it, because it accepts a whole
 * subtree as a new field's value without decomposing it; {@code DynamicOps#mergeToMap(Object, Object)}
 * cannot reach it the same way, because it merges two already-valid groups' own direct fields rather
 * than nesting one group inside the other, and a valid group's direct fields are themselves always
 * shallow enough that their union stays within the ceiling. The library wraps whatever a fix throws
 * in an exception of its own, so this migrator unwraps that one case before it leaves - a violation a
 * caller cannot recognize by type is a violation a caller has to read a message to find, and that is
 * the defect this framework's two exception families exist to avoid. Rewrite the fix to produce the
 * destination shape in one step rather than by wrapping the tree repeatedly.
 *
 * <p>Everything else the library raises travels out unchanged, the wrapper included, and the three
 * refusals above arrive that way: an {@code UnsupportedOperationException} naming what the tree has
 * no node for, as the cause of the library's own exception, which additionally names the fix that
 * asked. Only the violation is lifted back out, because only the violation is one a caller has to
 * recognize by type. A mistake in the mapping - reading a field an old, legitimate shape never
 * guaranteed - has no exception family of its own in this framework either, and arrives the same
 * way.
 *
 * <h2>Diagnostics</h2>
 *
 * <p>The library reports what it did through a {@code DataFixerContext}, and this migrator chooses
 * none: whichever context the {@code DataFixer} was built with is the one every migration uses, so
 * the destination of that output stays with whoever assembled the fixer.
 *
 * <h2>Thread safety</h2>
 *
 * <p>Immutable, and safe to share across connections provided the {@code DataFixer} it was given is
 * - a built fixer's registry is frozen, and the tree operations this class supplies hold no state
 * and mutate no node. One migrator serves every connection needing its version pair.
 *
 * {@snippet lang=java :
 * DataVersion one = new DataVersion(1);
 * DataVersion two = new DataVersion(2);
 * TypeReference status = new TypeReference("player_status");
 *
 * // RenamesEntityId is a DataFix<PacketTree> whose apply() is
 * //     input.remove("entityId").set("entity", input.get("entityId"))
 * DataFixer fixer = new DataFixerBuilder(two).addFix(status, new RenamesEntityId()).build();
 *
 * DatafixersMigrator migrator = new DatafixersMigrator(fixer, status, one, two);
 *
 * PacketTree asVersionOneWroteIt = new PacketTree.Fields(List.of(
 *         new PacketTree.NamedField("entityId", PacketTree.readVarInt(incoming))));
 *
 * if (migrator.supports(MigrationDirection.FORWARD)) {
 *     PacketTree migrated = migrator.migrate(asVersionOneWroteIt, MigrationDirection.FORWARD);
 *
 *     // Written back as a plain VarInt under its new name: the leaf moved, and it took the wire
 *     // form it was read under along with it.
 *     migrated.write(PacketBuffer.wrapping(outgoing));
 * }
 *
 * // Refused, with a message naming version 1 and version 2 rather than only this class.
 * migrator.migrate(asVersionOneWroteIt, MigrationDirection.BACKWARD);
 * }
 *
 * @author Erik Pförtner
 * @see de.splatgames.aether.connex.migration.PacketMigrator
 * @see de.splatgames.aether.connex.migration.PacketTree
 * @since 0.1.0
 */
public final class DatafixersMigrator extends PacketMigrator<PacketTree> {

    /**
     * The fixer holding the registered fixes, frozen by the builder that produced it.
     */
    private final DataFixer fixer;

    /**
     * Which packet's fixes to run, as the fixes were registered.
     */
    private final TypeReference type;

    /**
     * The version a packet handed to this migrator was written by.
     */
    private final DataVersion fromVersion;

    /**
     * The version a packet leaving this migrator is read by.
     */
    private final DataVersion toVersion;

    /**
     * Creates a migrator for one packet type across one pair of versions.
     *
     * <p>Every mistake a caller can make here is refused now rather than on the first packet: a
     * target version that does not follow its source would make this migrator's forward direction a
     * no-op or a backward migration in disguise, and a target above the fixer's own current version
     * is a range that fixer cannot run at all.
     *
     * @param fixer       the fixer whose registered fixes rewrite the packet
     * @param type        the type reference the fixes for this packet were registered under
     * @param fromVersion the version a packet arriving here was written by
     * @param toVersion   the version a packet leaving here is read by, above {@code fromVersion} and
     *                    no higher than the fixer's own current version
     * @throws NullPointerException     if any argument is {@code null}
     * @throws IllegalArgumentException if {@code toVersion} is not above {@code fromVersion}, or is
     *                                  above the fixer's current version
     */
    public DatafixersMigrator(final @NotNull DataFixer fixer,
                              final @NotNull TypeReference type,
                              final @NotNull DataVersion fromVersion,
                              final @NotNull DataVersion toVersion) {
        Objects.requireNonNull(fixer, "fixer");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(fromVersion, "fromVersion");
        Objects.requireNonNull(toVersion, "toVersion");
        if (fromVersion.compareTo(toVersion) >= 0) {
            throw new IllegalArgumentException("A forward-only migrator runs from a version to a later "
                    + "one, but was given " + fromVersion.getVersion() + " to " + toVersion.getVersion()
                    + ". A pair in that order describes no migration this migrator could perform, and "
                    + "it would answer supports(FORWARD) with true regardless.");
        }
        final DataVersion current = fixer.currentVersion();
        if (toVersion.compareTo(current) > 0) {
            throw new IllegalArgumentException("This migrator would ask the fixer to reach version "
                    + toVersion.getVersion() + ", which is above the version " + current.getVersion()
                    + " that fixer was built as current. Build the fixer as current at "
                    + toVersion.getVersion() + " or later.");
        }
        this.fixer = fixer;
        this.type = type;
        this.fromVersion = fromVersion;
        this.toVersion = toVersion;
    }

    /**
     * Reports that this migrator migrates forward and declines backward.
     *
     * <p>The answer depends on nothing but the direction, so it is the same every time it is asked.
     *
     * @param direction the direction the caller intends to migrate in, never {@code null}
     * @return {@code true} for {@link MigrationDirection#FORWARD}, {@code false} for
     *         {@link MigrationDirection#BACKWARD}
     */
    @Override
    protected boolean supportsDirection(final @NotNull MigrationDirection direction) {
        return direction == MigrationDirection.FORWARD;
    }

    /**
     * Runs the fixes registered between this migrator's two versions over the packet.
     *
     * <p>The packet is not modified: every node the tree form has is immutable, so each fix produces
     * a new tree and the argument is returned only where no registered fix touched it.
     *
     * @param packet    the packet as the source version wrote it, never {@code null}
     * @param direction always {@link MigrationDirection#FORWARD}, the only direction this migrator
     *                  claims
     * @return the packet in the shape the destination version reads, never {@code null}
     * @throws ProtocolViolationException if a fix nests the tree past the depth a group may hold
     *                                    ({@code AC6000}), lifted back out of the exception the
     *                                    library wraps a failing fix in
     * @throws DataFixerException if the library itself refuses the migration, or a fix failed for
     *                                    any other reason - a fix asking for a value shape the tree
     *                                    form does not have arrives this way, with the
     *                                    {@link UnsupportedOperationException} naming it as the
     *                                    cause
     */
    @Override
    protected @NotNull PacketTree migrateSupported(final @NotNull PacketTree packet,
                                                   final @NotNull MigrationDirection direction) {
        final Dynamic<PacketTree> input = new Dynamic<>(TreeOps.INSTANCE, packet);
        try {
            return this.fixer.update(this.type, input, this.fromVersion, this.toVersion).value();
        } catch (final DataFixerException failed) {
            throw violationWithin(failed);
        }
    }

    /**
     * Names this migrator's packet type and version pair, which its class name cannot.
     *
     * @return the phrase the refusal message reads, never {@code null}
     */
    @Override
    protected @NotNull String describe() {
        return "The Aether Datafixers migrator for " + this.type.getId() + ", version "
                + this.fromVersion.getVersion() + " to version " + this.toVersion.getVersion();
    }

    /**
     * The most cause links this walk ever follows before giving up and returning the exception it
     * started with.
     *
     * <p>A cause chain is not guaranteed to be a chain at all: {@link Throwable#initCause(Throwable)}
     * refuses only a throwable naming itself, so two exceptions can legally hold each other as cause
     * and turn an unbounded walk into an infinite loop reachable from whatever a fix threw. Nothing
     * in this tree is ever nested past {@link de.splatgames.aether.connex.migration.PacketTree#MAX_TREE_DEPTH}
     * levels, so a genuine {@link ProtocolViolationException} is always found well inside this many
     * steps; the bound exists for the cause chain that is not a chain, not for a legitimately deep
     * one.
     */
    private static final int MAX_CAUSE_CHAIN_STEPS = 64;

    /**
     * Returns the violation a failing fix raised, or the library's own exception where the failure
     * was not one.
     *
     * <p>The library catches whatever a fix throws and wraps it, which would leave a caller unable to
     * tell a peer's misbehavior from a broken fix by type. Only that one case is unwrapped; every
     * other failure keeps the library's exception, because the framework has no family to claim it
     * for.
     *
     * <p>The walk is bounded at {@link #MAX_CAUSE_CHAIN_STEPS}: a cause chain a fix's own exception
     * built is not guaranteed to terminate, since two throwables may legally hold each other as cause,
     * and an unbounded walk over one is an infinite loop this migrator would hand the caller instead
     * of an answer.
     *
     * @param failed the exception the library raised
     * @return the violation to raise instead, or {@code failed} itself
     */
    private static @NotNull RuntimeException violationWithin(final @NotNull DataFixerException failed) {
        Throwable cause = failed.getCause();
        for (int step = 0; step < MAX_CAUSE_CHAIN_STEPS && cause != null; step++) {
            if (cause instanceof ProtocolViolationException violation) {
                return violation;
            }
            cause = cause.getCause();
        }
        return failed;
    }

    /**
     * The tree form, spoken as the value model the library's fixes are written against.
     *
     * <p>Stateless and shared: every method reads its arguments and builds new nodes, so one
     * instance serves every migration on every thread. Each operation the tree form has no shape for
     * refuses where it is called - {@link DatafixersMigrator}'s own documentation lists the three
     * and says what to do instead - because approximating one would invent a convention the tree
     * does not have, and the wire would be what discovered it.
     */
    private static final class TreeOps implements DynamicOps<PacketTree> {

        /**
         * The sentence every refusal that comes down to a field name shares.
         */
        private static final String NAME_IS_NOT_A_VALUE = "a field name: a name is never written and "
                + "never read, so nothing in the tree stands for one. Address a field by its name "
                + "with Dynamic#get(String), #set(String, Dynamic) and #remove(String).";

        /**
         * The sentence every refusal that comes down to the missing list node shares.
         */
        private static final String NO_LIST_SHAPE = "This tree has no list node. A count-prefixed "
                + "sequence is a variable-length integer leaf naming the count followed by that many "
                + "children of one group, so read and rewrite those as the ordinary fields they are.";

        private static final TreeOps INSTANCE = new TreeOps();

        private TreeOps() {
        }

        @Override
        public @NotNull PacketTree empty() {
            throw noSuchShape("an absent value", "a field is either in its group or it is not, and "
                    + "nothing stands between the two. Take a field out with Dynamic#remove(String)");
        }

        @Override
        public @NotNull PacketTree emptyMap() {
            return new PacketTree.Fields(List.of());
        }

        @Override
        public @NotNull PacketTree emptyList() {
            throw noListShape();
        }

        @Override
        public boolean isMap(final @NotNull PacketTree value) {
            Objects.requireNonNull(value, "value");
            return value instanceof PacketTree.Fields;
        }

        @Override
        public boolean isList(final @NotNull PacketTree value) {
            Objects.requireNonNull(value, "value");
            return false;
        }

        @Override
        public boolean isString(final @NotNull PacketTree value) {
            Objects.requireNonNull(value, "value");
            return value instanceof PacketTree.Text;
        }

        @Override
        public boolean isNumber(final @NotNull PacketTree value) {
            Objects.requireNonNull(value, "value");
            return numberOf(value) != null;
        }

        @Override
        public boolean isBoolean(final @NotNull PacketTree value) {
            Objects.requireNonNull(value, "value");
            return value instanceof PacketTree.Bool;
        }

        @Override
        public @NotNull PacketTree createString(final @NotNull String value) {
            Objects.requireNonNull(value, "value");
            throw noSuchShape("a string built without its maximum", "the maximum bounds what reading "
                    + "the field back allocates and comes from the field's own declaration. Build a "
                    + "PacketTree.Text with the maximum the destination version declares");
        }

        @Override
        public @NotNull PacketTree createInt(final int value) {
            throw noSuchShape("an int built without its wire form", "an int is written as a "
                    + "fixed-width, a variable-length or a zig-zag field and each spells a different "
                    + "sequence of bytes. Build a PacketTree.Int32 naming the form the destination "
                    + "version declares");
        }

        @Override
        public @NotNull PacketTree createLong(final long value) {
            throw noSuchShape("a long built without its wire form", "a long is written as a "
                    + "fixed-width, a variable-length or a zig-zag field and each spells a different "
                    + "sequence of bytes. Build a PacketTree.Int64 naming the form the destination "
                    + "version declares");
        }

        @Override
        public @NotNull PacketTree createFloat(final float value) {
            return new PacketTree.Float32(value);
        }

        @Override
        public @NotNull PacketTree createDouble(final double value) {
            return new PacketTree.Float64(value);
        }

        @Override
        public @NotNull PacketTree createByte(final byte value) {
            return new PacketTree.Int8(value);
        }

        @Override
        public @NotNull PacketTree createShort(final short value) {
            return new PacketTree.Int16(value);
        }

        @Override
        public @NotNull PacketTree createBoolean(final boolean value) {
            return new PacketTree.Bool(value);
        }

        @Override
        public @NotNull PacketTree createNumeric(final @NotNull Number value) {
            Objects.requireNonNull(value, "value");
            throw noSuchShape("a number built without its wire form", "six of the tree's leaves hold "
                    + "a number and a Number says which of them it came from only by its own class. "
                    + "Build the leaf the destination version declares");
        }

        @Override
        public @NotNull DataResult<String> getStringValue(final @NotNull PacketTree input) {
            Objects.requireNonNull(input, "input");
            if (input instanceof PacketTree.Text text) {
                return DataResult.success(text.value());
            }
            return DataResult.error("This field is " + described(input) + " rather than a string.");
        }

        @Override
        public @NotNull DataResult<Number> getNumberValue(final @NotNull PacketTree input) {
            Objects.requireNonNull(input, "input");
            final Number number = numberOf(input);
            if (number != null) {
                return DataResult.success(number);
            }
            return DataResult.error("This field is " + described(input) + " rather than a number.");
        }

        @Override
        public @NotNull DataResult<Boolean> getBooleanValue(final @NotNull PacketTree input) {
            Objects.requireNonNull(input, "input");
            if (input instanceof PacketTree.Bool flag) {
                return DataResult.success(flag.value());
            }
            return DataResult.error("This field is " + described(input) + " rather than a boolean.");
        }

        @Override
        public @NotNull PacketTree createList(final @NotNull Stream<PacketTree> values) {
            Objects.requireNonNull(values, "values");
            throw noListShape();
        }

        @Override
        public @NotNull DataResult<Stream<PacketTree>> getList(final @NotNull PacketTree input) {
            Objects.requireNonNull(input, "input");
            return DataResult.error(NO_LIST_SHAPE);
        }

        @Override
        public @NotNull DataResult<PacketTree> mergeToList(final @NotNull PacketTree list,
                                                           final @NotNull PacketTree value) {
            Objects.requireNonNull(list, "list");
            Objects.requireNonNull(value, "value");
            return DataResult.error(NO_LIST_SHAPE);
        }

        @Override
        public @Nullable PacketTree get(final @NotNull PacketTree value, final @NotNull String key) {
            Objects.requireNonNull(value, "value");
            Objects.requireNonNull(key, "key");
            if (!(value instanceof PacketTree.Fields group)) {
                return null;
            }
            for (final PacketTree.NamedField field : group.fields()) {
                if (field.name().equals(key)) {
                    return field.value();
                }
            }
            return null;
        }

        @Override
        public @NotNull PacketTree set(final @NotNull PacketTree value,
                                       final @NotNull String key,
                                       final @NotNull PacketTree newValue) {
            Objects.requireNonNull(value, "value");
            Objects.requireNonNull(key, "key");
            Objects.requireNonNull(newValue, "newValue");
            if (key.isBlank()) {
                throw noSuchShape("a field addressed by a blank name", "a name is what a migrator "
                        + "addresses a field by, and NamedField itself refuses one that carries "
                        + "nothing to address it with. Give the field a non-blank name before calling "
                        + "Dynamic#set(String, Dynamic)");
            }
            if (!(value instanceof PacketTree.Fields group)) {
                throw noSuchShape("a named field on " + described(value), "only a group holds named "
                        + "fields, and turning a leaf into one would drop the value the leaf carries. "
                        + "Set the field on the group that holds this leaf");
            }
            return new PacketTree.Fields(withField(group.fields(), key, newValue));
        }

        @Override
        public @NotNull PacketTree remove(final @NotNull PacketTree value, final @NotNull String key) {
            Objects.requireNonNull(value, "value");
            Objects.requireNonNull(key, "key");
            if (!(value instanceof PacketTree.Fields group)) {
                return value;
            }
            final List<PacketTree.NamedField> remaining = new ArrayList<>(group.fields().size());
            for (final PacketTree.NamedField field : group.fields()) {
                if (!field.name().equals(key)) {
                    remaining.add(field);
                }
            }
            return new PacketTree.Fields(remaining);
        }

        @Override
        public boolean has(final @NotNull PacketTree value, final @NotNull String key) {
            Objects.requireNonNull(value, "value");
            Objects.requireNonNull(key, "key");
            return get(value, key) != null;
        }

        @Override
        public @NotNull PacketTree createMap(final @NotNull Stream<Pair<PacketTree, PacketTree>> entries) {
            Objects.requireNonNull(entries, "entries");
            throw noSuchShape("a group built from key nodes", NAME_IS_NOT_A_VALUE);
        }

        @Override
        public @NotNull DataResult<Stream<Pair<PacketTree, PacketTree>>> getMapEntries(
                final @NotNull PacketTree input) {
            Objects.requireNonNull(input, "input");
            return DataResult.error("This tree has no node for " + NAME_IS_NOT_A_VALUE);
        }

        @Override
        public @NotNull DataResult<PacketTree> mergeToMap(final @NotNull PacketTree map,
                                                          final @NotNull PacketTree key,
                                                          final @NotNull PacketTree value) {
            Objects.requireNonNull(map, "map");
            Objects.requireNonNull(key, "key");
            Objects.requireNonNull(value, "value");
            return DataResult.error("This tree has no node for " + NAME_IS_NOT_A_VALUE);
        }

        @Override
        public @NotNull DataResult<PacketTree> mergeToMap(final @NotNull PacketTree map,
                                                          final @NotNull PacketTree other) {
            Objects.requireNonNull(map, "map");
            Objects.requireNonNull(other, "other");
            if (!(map instanceof PacketTree.Fields target)) {
                return DataResult.error("Fields are merged into a group, and this one is "
                        + described(map) + ".");
            }
            if (!(other instanceof PacketTree.Fields source)) {
                return DataResult.error("Fields are merged from a group, and this one is "
                        + described(other) + ".");
            }
            List<PacketTree.NamedField> merged = target.fields();
            for (final PacketTree.NamedField field : source.fields()) {
                merged = withField(merged, field.name(), field.value());
            }
            return DataResult.success(new PacketTree.Fields(merged));
        }

        @Override
        public <U> @NotNull PacketTree convertTo(final @NotNull DynamicOps<U> ops,
                                                 final @NotNull U input) {
            Objects.requireNonNull(ops, "ops");
            Objects.requireNonNull(input, "input");
            throw noSuchShape("a tree converted from another value model", "no other model carries "
                    + "the wire form of an integer field or the maximum of a length-prefixed one, so "
                    + "every leaf converted in would have to be guessed at and the peer would be what "
                    + "discovered the guess. Read the packet into a tree with PacketTree's own reads");
        }

        /**
         * Returns the fields with one of them replaced where it stands, or appended when the group
         * did not hold it.
         *
         * <p>Replacing in place is what keeps a rewritten field on the wire where the group had it,
         * and order is the only addressing the wire has.
         *
         * @param fields   the group's fields, in wire order
         * @param key      the name to set
         * @param newValue the subtree to set under that name
         * @return a fresh list, never {@code null}
         */
        private static @NotNull List<PacketTree.NamedField> withField(
                final @NotNull List<PacketTree.NamedField> fields,
                final @NotNull String key,
                final @NotNull PacketTree newValue) {
            final List<PacketTree.NamedField> updated = new ArrayList<>(fields.size() + 1);
            boolean replaced = false;
            for (final PacketTree.NamedField field : fields) {
                if (field.name().equals(key)) {
                    updated.add(new PacketTree.NamedField(key, newValue));
                    replaced = true;
                } else {
                    updated.add(field);
                }
            }
            if (!replaced) {
                updated.add(new PacketTree.NamedField(key, newValue));
            }
            return updated;
        }

        /**
         * Returns the node's value as a {@link Number} where the node holds one.
         *
         * @param value the node to read
         * @return the number, or {@code null} if this node is not one of the six numeric leaves
         */
        private static @Nullable Number numberOf(final @NotNull PacketTree value) {
            return switch (value) {
                case PacketTree.Int8 leaf -> leaf.value();
                case PacketTree.Int16 leaf -> leaf.value();
                case PacketTree.Int32 leaf -> leaf.value();
                case PacketTree.Int64 leaf -> leaf.value();
                case PacketTree.Float32 leaf -> leaf.value();
                case PacketTree.Float64 leaf -> leaf.value();
                default -> null;
            };
        }

        /**
         * Names the shape a node has, for a message saying it is not the shape that was asked for.
         *
         * @param value the node to describe
         * @return the description, never {@code null}
         */
        private static @NotNull String described(final @NotNull PacketTree value) {
            if (value instanceof PacketTree.Leaf leaf) {
                return "a leaf written as " + leaf.form();
            }
            return "a group of fields";
        }

        /**
         * Refuses an operation whose result the tree form has no node for.
         *
         * @param shape   what was asked for
         * @param instead why the tree has no node for it, and what to do
         * @return the exception to throw, so a caller can write {@code throw}
         */
        private static @NotNull UnsupportedOperationException noSuchShape(final @NotNull String shape,
                                                                          final @NotNull String instead) {
            return new UnsupportedOperationException("The tree form has no node for " + shape + ": "
                    + instead + ".");
        }

        /**
         * Refuses an operation over the list shape the tree form does not have.
         *
         * @return the exception to throw, so a caller can write {@code throw}
         */
        private static @NotNull UnsupportedOperationException noListShape() {
            return new UnsupportedOperationException(NO_LIST_SHAPE);
        }
    }
}
