package de.splatgames.aether.connex.codec;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.Arrays;
import java.util.ConcurrentModificationException;
import java.util.Iterator;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;

/**
 * A mutable map that iterates in the order its entries were added, and that can take entries known to
 * be distinct without comparing them with one another.
 *
 * <p>This is the map a map codec decodes into when its keys are of a type whose order the JDK's own
 * hash map cannot use. A {@link java.util.LinkedHashMap} compares a new key with every key of the same
 * hash code before it adds it, and for keys that are not {@link Comparable} it has nothing better than
 * {@code equals} to do it with, so a map whose keys share one hash code takes time quadratic in its
 * size to build. The decode already knows that its keys are distinct - it compared their encodings -
 * and {@link #appendDistinct(Object, Object)} adds an entry on that knowledge alone, so building the
 * map takes time linear in its size whatever the keys' hash codes are.
 *
 * <p>Everything else is an ordinary map. Lookups, {@link #put(Object, Object)} and
 * {@link #remove(Object)} find a key by its hash code and {@code equals}, the way a
 * {@link java.util.HashMap} does for keys that are not {@code Comparable}, iteration follows the order
 * entries were added in, and a key put again keeps its place. {@code null} keys and values are
 * allowed. The iterators fail fast on a change made other than through them.
 *
 * <p>Not thread-safe: one decode builds it on one thread and hands it to the caller, who owns it from
 * then on.
 *
 * @param <K> the type of key
 * @param <V> the type of value
 * @author Erik Pförtner
 * @since 0.1.1
 */
final class ArrivalOrderMap<K, V> extends AbstractMap<K, V> {

    /**
     * The fewest slots the table has, a power of two like every size it takes.
     */
    private static final int SMALLEST_TABLE = 16;

    /**
     * The largest table, the largest power of two an array can have.
     */
    private static final int LARGEST_TABLE = 1 << 30;

    /**
     * The slots, each the first node of the entries whose spread hash falls there. Always a power of
     * two long, so a slot is a mask rather than a division.
     */
    private Node<K, V>[] table;

    /**
     * The entry added first, or {@code null} for an empty map.
     */
    private @Nullable Node<K, V> head;

    /**
     * The entry added last, or {@code null} for an empty map.
     */
    private @Nullable Node<K, V> tail;

    /**
     * How many entries the map holds.
     */
    private int size;

    /**
     * How many structural changes the map has seen, read by its iterators to fail fast.
     */
    private int modCount;

    /**
     * The entry view, made on first use.
     */
    private @Nullable Set<Map.Entry<K, V>> entries;

    /**
     * Creates an empty map with room for the given number of entries before its table grows.
     *
     * @param expectedEntries how many entries are expected, not negative
     */
    ArrivalOrderMap(final int expectedEntries) {
        this.table = newTable(tableLengthFor(expectedEntries));
    }

    /**
     * Adds an entry whose key the caller knows no entry of this map has, without looking for it.
     *
     * <p>The key's {@code hashCode} is asked once and its {@code equals} not at all. A key that this
     * map does in fact already hold ends up in it twice; the one caller compares encodings first,
     * which is what makes that impossible for a codec whose encoding is canonical.
     *
     * @param key   the key, which no entry of this map has
     * @param value the value
     */
    void appendDistinct(final @Nullable K key, final @Nullable V value) {
        growFor(this.size + 1);
        final Node<K, V> node = new Node<>(spread(key), key, value);
        linkIntoSlot(node, this.table);
        linkAtTail(node);
        this.size++;
        this.modCount++;
    }

    /**
     * {@inheritDoc}
     *
     * @return the number of entries
     */
    @Override
    public int size() {
        return this.size;
    }

    /**
     * {@inheritDoc}
     *
     * @param key the key to look for
     * @return whether an entry has that key
     */
    @Override
    public boolean containsKey(final @Nullable Object key) {
        return find(key) != null;
    }

    /**
     * {@inheritDoc}
     *
     * @param key the key to look for
     * @return the value of the entry with that key, or {@code null} if there is none
     */
    @Override
    public @Nullable V get(final @Nullable Object key) {
        final Node<K, V> node = find(key);
        return node == null ? null : node.value;
    }

    /**
     * {@inheritDoc}
     *
     * <p>A key already present keeps its place in the order; a new one goes to the end.
     *
     * @param key   the key
     * @param value the value
     * @return the value the key had before, or {@code null} if it had none
     */
    @Override
    public @Nullable V put(final @Nullable K key, final @Nullable V value) {
        final Node<K, V> present = find(key);
        if (present != null) {
            final V before = present.value;
            present.value = value;
            return before;
        }
        appendDistinct(key, value);
        return null;
    }

    /**
     * {@inheritDoc}
     *
     * @param key the key of the entry to remove
     * @return the value the removed entry had, or {@code null} if there was none
     */
    @Override
    public @Nullable V remove(final @Nullable Object key) {
        final Node<K, V> node = find(key);
        if (node == null) {
            return null;
        }
        unlink(node);
        return node.value;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void clear() {
        if (this.size == 0) {
            return;
        }
        Arrays.fill(this.table, null);
        this.head = null;
        this.tail = null;
        this.size = 0;
        this.modCount++;
    }

    /**
     * {@inheritDoc}
     *
     * <p>The view iterates in the order the entries were added, and removing through it or through its
     * iterator removes from this map.
     *
     * @return the entries, as a view
     */
    @Override
    public @NotNull Set<Map.Entry<K, V>> entrySet() {
        final Set<Map.Entry<K, V>> view = this.entries;
        if (view != null) {
            return view;
        }
        final Set<Map.Entry<K, V>> made = new EntryView();
        this.entries = made;
        return made;
    }

    /**
     * Returns the node with the given key, comparing hash codes before calling {@code equals}.
     *
     * @param key the key to look for
     * @return the node, or {@code null} if no entry has that key
     */
    private @Nullable Node<K, V> find(final @Nullable Object key) {
        final int hash = spread(key);
        final Node<K, V>[] slots = this.table;
        for (Node<K, V> node = slots[hash & (slots.length - 1)]; node != null; node = node.nextInSlot) {
            if (node.hash == hash && Objects.equals(node.key, key)) {
                return node;
            }
        }
        return null;
    }

    /**
     * Takes a node out of its slot and out of the order.
     *
     * @param node a node of this map
     */
    private void unlink(final @NotNull Node<K, V> node) {
        final Node<K, V>[] slots = this.table;
        final int slot = node.hash & (slots.length - 1);
        Node<K, V> previous = null;
        for (Node<K, V> current = slots[slot]; current != null; current = current.nextInSlot) {
            if (current == node) {
                if (previous == null) {
                    slots[slot] = current.nextInSlot;
                } else {
                    previous.nextInSlot = current.nextInSlot;
                }
                break;
            }
            previous = current;
        }
        node.nextInSlot = null;
        final Node<K, V> before = node.before;
        final Node<K, V> after = node.after;
        if (before == null) {
            this.head = after;
        } else {
            before.after = after;
        }
        if (after == null) {
            this.tail = before;
        } else {
            after.before = before;
        }
        node.before = null;
        node.after = null;
        this.size--;
        this.modCount++;
    }

    /**
     * Doubles the table until it holds the given number of entries at a load of three quarters.
     *
     * @param entries how many entries the table is about to hold
     */
    private void growFor(final int entries) {
        final int wanted = tableLengthFor(entries);
        if (wanted <= this.table.length) {
            return;
        }
        final Node<K, V>[] grown = newTable(wanted);
        for (Node<K, V> node = this.head; node != null; node = node.after) {
            node.nextInSlot = null;
            linkIntoSlot(node, grown);
        }
        this.table = grown;
    }

    /**
     * Puts a node first in its slot of the given table.
     *
     * @param node  the node
     * @param slots the table
     */
    private static <K, V> void linkIntoSlot(final @NotNull Node<K, V> node, final @NotNull Node<K, V>[] slots) {
        final int slot = node.hash & (slots.length - 1);
        node.nextInSlot = slots[slot];
        slots[slot] = node;
    }

    /**
     * Puts a node last in the order.
     *
     * @param node the node
     */
    private void linkAtTail(final @NotNull Node<K, V> node) {
        final Node<K, V> last = this.tail;
        node.before = last;
        if (last == null) {
            this.head = node;
        } else {
            last.after = node;
        }
        this.tail = node;
    }

    /**
     * Returns the table length that holds the given number of entries at a load of three quarters.
     *
     * @param entries how many entries, not negative
     * @return a power of two from {@link #SMALLEST_TABLE} through {@link #LARGEST_TABLE}
     */
    private static int tableLengthFor(final int entries) {
        final long needed = Math.max(SMALLEST_TABLE, ((long) entries * 4 + 2) / 3);
        if (needed >= LARGEST_TABLE) {
            return LARGEST_TABLE;
        }
        return Integer.highestOneBit((int) needed - 1) << 1;
    }

    /**
     * Mixes the high bits of a key's hash code into the low ones the slot is taken from, as
     * {@link java.util.HashMap} does.
     *
     * @param key the key, possibly {@code null}
     * @return the spread hash
     */
    private static int spread(final @Nullable Object key) {
        final int hash = Objects.hashCode(key);
        return hash ^ (hash >>> 16);
    }

    /**
     * Allocates a table of the given length.
     *
     * @param length a power of two
     * @return the empty table
     */
    @SuppressWarnings("unchecked")
    private static <K, V> Node<K, V>[] newTable(final int length) {
        return (Node<K, V>[]) new Node<?, ?>[length];
    }

    /**
     * One entry: in a slot's chain, and in the order of the map.
     *
     * @param <K> the type of key
     * @param <V> the type of value
     */
    private static final class Node<K, V> implements Map.Entry<K, V> {

        /**
         * The spread hash of the key, kept so that neither a lookup nor a resize asks for it again.
         */
        private final int hash;

        /**
         * The key.
         */
        private final @Nullable K key;

        /**
         * The value, replaced by {@link #setValue(Object)} and by a put of the same key.
         */
        private @Nullable V value;

        /**
         * The next node of the same slot.
         */
        private @Nullable Node<K, V> nextInSlot;

        /**
         * The node added just before this one.
         */
        private @Nullable Node<K, V> before;

        /**
         * The node added just after this one.
         */
        private @Nullable Node<K, V> after;

        /**
         * Creates a node that is in no slot and in no order yet.
         *
         * @param hash  the spread hash of the key
         * @param key   the key
         * @param value the value
         */
        private Node(final int hash, final @Nullable K key, final @Nullable V value) {
            this.hash = hash;
            this.key = key;
            this.value = value;
        }

        /**
         * {@inheritDoc}
         *
         * @return the key
         */
        @Override
        public @Nullable K getKey() {
            return this.key;
        }

        /**
         * {@inheritDoc}
         *
         * @return the value
         */
        @Override
        public @Nullable V getValue() {
            return this.value;
        }

        /**
         * {@inheritDoc}
         *
         * @param replacement the new value
         * @return the value before
         */
        @Override
        public @Nullable V setValue(final @Nullable V replacement) {
            final V before = this.value;
            this.value = replacement;
            return before;
        }

        /**
         * {@inheritDoc}
         *
         * @param other the object to compare with
         * @return whether it is an entry with an equal key and an equal value
         */
        @Override
        public boolean equals(final @Nullable Object other) {
            return other instanceof final Map.Entry<?, ?> entry
                    && Objects.equals(this.key, entry.getKey())
                    && Objects.equals(this.value, entry.getValue());
        }

        /**
         * {@inheritDoc}
         *
         * @return the hash code {@link Map.Entry#hashCode()} specifies
         */
        @Override
        public int hashCode() {
            return Objects.hashCode(this.key) ^ Objects.hashCode(this.value);
        }

        /**
         * Returns the key and the value joined by an equals sign, as the JDK's entries do.
         *
         * @return {@code key=value}
         */
        @Override
        public @NotNull String toString() {
            return this.key + "=" + this.value;
        }
    }

    /**
     * The entry view of {@link #entrySet()}.
     */
    private final class EntryView extends AbstractSet<Map.Entry<K, V>> {

        /**
         * {@inheritDoc}
         *
         * @return an iterator in the order the entries were added
         */
        @Override
        public @NotNull Iterator<Map.Entry<K, V>> iterator() {
            return new InOrder();
        }

        /**
         * {@inheritDoc}
         *
         * @return the number of entries
         */
        @Override
        public int size() {
            return ArrivalOrderMap.this.size;
        }

        /**
         * {@inheritDoc}
         *
         * @param candidate the object to look for
         * @return whether it is an entry this map holds, key and value
         */
        @Override
        public boolean contains(final @Nullable Object candidate) {
            if (!(candidate instanceof final Map.Entry<?, ?> entry)) {
                return false;
            }
            final Node<K, V> node = find(entry.getKey());
            return node != null && Objects.equals(node.value, entry.getValue());
        }

        /**
         * {@inheritDoc}
         *
         * @param candidate the entry to remove
         * @return whether this map held it, key and value, and no longer does
         */
        @Override
        public boolean remove(final @Nullable Object candidate) {
            if (!(candidate instanceof final Map.Entry<?, ?> entry)) {
                return false;
            }
            final Node<K, V> node = find(entry.getKey());
            if (node == null || !Objects.equals(node.value, entry.getValue())) {
                return false;
            }
            unlink(node);
            return true;
        }

        /**
         * {@inheritDoc}
         */
        @Override
        public void clear() {
            ArrivalOrderMap.this.clear();
        }
    }

    /**
     * An iterator over the entries in the order they were added, failing fast on a change made other
     * than through it.
     */
    private final class InOrder implements Iterator<Map.Entry<K, V>> {

        /**
         * The node {@link #next()} returns next.
         */
        private @Nullable Node<K, V> upcoming = ArrivalOrderMap.this.head;

        /**
         * The node {@link #next()} returned last, which {@link #remove()} removes.
         */
        private @Nullable Node<K, V> returned;

        /**
         * The map's change count this iterator expects.
         */
        private int expectedModCount = ArrivalOrderMap.this.modCount;

        /**
         * {@inheritDoc}
         *
         * @return whether an entry is left
         */
        @Override
        public boolean hasNext() {
            return this.upcoming != null;
        }

        /**
         * {@inheritDoc}
         *
         * @return the next entry
         * @throws NoSuchElementException          if none is left
         * @throws ConcurrentModificationException if the map was changed other than through this
         *                                         iterator
         */
        @Override
        public @NotNull Map.Entry<K, V> next() {
            if (ArrivalOrderMap.this.modCount != this.expectedModCount) {
                throw new ConcurrentModificationException();
            }
            final Node<K, V> node = this.upcoming;
            if (node == null) {
                throw new NoSuchElementException();
            }
            this.upcoming = node.after;
            this.returned = node;
            return node;
        }

        /**
         * {@inheritDoc}
         *
         * @throws IllegalStateException           if {@link #next()} has not been called since the
         *                                         last removal
         * @throws ConcurrentModificationException if the map was changed other than through this
         *                                         iterator
         */
        @Override
        public void remove() {
            final Node<K, V> node = this.returned;
            if (node == null) {
                throw new IllegalStateException();
            }
            if (ArrivalOrderMap.this.modCount != this.expectedModCount) {
                throw new ConcurrentModificationException();
            }
            this.returned = null;
            unlink(node);
            this.expectedModCount = ArrivalOrderMap.this.modCount;
        }
    }
}
