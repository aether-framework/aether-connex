package de.splatgames.aether.connex.codec;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.ConcurrentModificationException;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.SplittableRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The map a map codec decodes into for keys the JDK's hash map cannot order, checked against
 * {@link LinkedHashMap} as the model: the same operations in the same order give the same answers,
 * the same contents and the same iteration order.
 */
class ArrivalOrderMapTest {

    private static final long SEED = 20261226L;

    private static final int RUNS = 300;

    private static final int OPERATIONS_PER_RUN = 400;

    @Test
    void everySequenceOfOperationsAnswersAsALinkedHashMapDoes() {
        final SplittableRandom random = new SplittableRandom(SEED);
        for (int run = 1; run <= RUNS; run++) {
            // Few distinct hash codes, so that most keys share a slot with others.
            final int hashes = 1 + random.nextInt(8);
            final ArrivalOrderMap<Key, Integer> subject = new ArrivalOrderMap<>(random.nextInt(0, 64));
            final Map<Key, Integer> model = new LinkedHashMap<>();
            for (int step = 1; step <= OPERATIONS_PER_RUN; step++) {
                final Key key = random.nextInt(20) == 0 ? null : new Key(random.nextInt(60), hashes);
                final Integer value = random.nextInt(10) == 0 ? null : random.nextInt(1000);
                final String where = "run " + run + " step " + step + " from seed " + SEED;
                switch (random.nextInt(9)) {
                    case 0, 1, 2 -> assertThat(subject.put(key, value)).as(where).isEqualTo(model.put(key, value));
                    case 3 -> assertThat(subject.remove(key)).as(where).isEqualTo(model.remove(key));
                    case 4 -> assertThat(subject.get(key)).as(where).isEqualTo(model.get(key));
                    case 5 -> assertThat(subject.containsKey(key)).as(where).isEqualTo(model.containsKey(key));
                    case 6 -> removeEveryNthThroughTheIterator(subject, model, 2 + random.nextInt(5));
                    case 7 -> {
                        if (!model.containsKey(key)) {
                            subject.appendDistinct(key, value);
                            model.put(key, value);
                        }
                    }
                    default -> {
                        if (random.nextInt(40) == 0) {
                            subject.clear();
                            model.clear();
                        } else {
                            setEveryValueThroughTheEntries(subject, model, random.nextInt(1000));
                        }
                    }
                }
                assertThat(subject.size()).as(where).isEqualTo(model.size());
            }
            assertThat(new ArrayList<>(subject.entrySet()))
                    .as("run %d: entries and their order", run)
                    .isEqualTo(new ArrayList<>(model.entrySet()));
            assertThat(subject).as("run %d: equals", run).isEqualTo(model);
            assertThat(subject.hashCode()).as("run %d: hashCode", run).isEqualTo(model.hashCode());
            assertThat(subject.toString()).as("run %d: toString", run).isEqualTo(model.toString());
        }
    }

    @Test
    void aKeyPutAgainKeepsItsPlaceAndANewOneGoesToTheEnd() {
        final ArrivalOrderMap<String, Integer> map = new ArrivalOrderMap<>(0);
        map.appendDistinct("a", 1);
        map.appendDistinct("b", 2);
        map.put("a", 3);
        map.put("c", 4);

        assertThat(map.keySet()).containsExactly("a", "b", "c");
        assertThat(map.values()).containsExactly(3, 2, 4);
    }

    @Test
    void theTableGrowsWithoutLosingAnEntryOrItsOrder() {
        final ArrivalOrderMap<Integer, Integer> map = new ArrivalOrderMap<>(0);
        final List<Integer> keys = new ArrayList<>();
        for (int key = 0; key < 10_000; key++) {
            map.appendDistinct(key, key * 2);
            keys.add(key);
        }

        assertThat(map.keySet()).containsExactlyElementsOf(keys);
        assertThat(map.get(9_999)).isEqualTo(19_998);
    }

    @Test
    void anIteratorFailsFastOnAChangeMadeAroundIt() {
        final ArrivalOrderMap<String, Integer> map = new ArrivalOrderMap<>(4);
        map.put("a", 1);
        map.put("b", 2);
        final Iterator<Map.Entry<String, Integer>> iterator = map.entrySet().iterator();
        iterator.next();

        map.put("c", 3);

        assertThatThrownBy(iterator::next).isInstanceOf(ConcurrentModificationException.class);
    }

    @Test
    void anIteratorRefusesToRemoveTwiceAndToReadPastTheEnd() {
        final ArrivalOrderMap<String, Integer> map = new ArrivalOrderMap<>(4);
        map.put("a", 1);
        final Iterator<String> iterator = map.keySet().iterator();

        assertThatThrownBy(iterator::remove).isInstanceOf(IllegalStateException.class);
        iterator.next();
        iterator.remove();
        assertThatThrownBy(iterator::remove).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(iterator::next).isInstanceOf(NoSuchElementException.class);
        assertThat(map).isEmpty();
    }

    @Test
    void theEntryViewAnswersAndRemovesByKeyAndValue() {
        final ArrivalOrderMap<String, Integer> map = new ArrivalOrderMap<>(4);
        map.put("a", 1);
        map.put("b", 2);

        assertThat(map.entrySet()).contains(Map.entry("a", 1)).doesNotContain(Map.entry("a", 2));
        assertThat(map.entrySet().remove(Map.entry("a", 2))).isFalse();
        assertThat(map.entrySet().remove(Map.entry("a", 1))).isTrue();
        assertThat(map.entrySet().remove("not an entry")).isFalse();
        assertThat(map).containsExactly(Map.entry("b", 2));
    }

    private static void removeEveryNthThroughTheIterator(final ArrivalOrderMap<Key, Integer> subject,
                                                         final Map<Key, Integer> model,
                                                         final int nth) {
        int index = 0;
        for (final Iterator<Map.Entry<Key, Integer>> iterator = subject.entrySet().iterator(); iterator.hasNext(); ) {
            iterator.next();
            if (index++ % nth == 0) {
                iterator.remove();
            }
        }
        index = 0;
        for (final Iterator<Map.Entry<Key, Integer>> iterator = model.entrySet().iterator(); iterator.hasNext(); ) {
            iterator.next();
            if (index++ % nth == 0) {
                iterator.remove();
            }
        }
    }

    private static void setEveryValueThroughTheEntries(final ArrivalOrderMap<Key, Integer> subject,
                                                       final Map<Key, Integer> model,
                                                       final int offset) {
        for (final Map.Entry<Key, Integer> entry : subject.entrySet()) {
            entry.setValue(entry.getValue() == null ? null : entry.getValue() + offset);
        }
        for (final Map.Entry<Key, Integer> entry : model.entrySet()) {
            entry.setValue(entry.getValue() == null ? null : entry.getValue() + offset);
        }
    }

    /**
     * A key whose hash code is one of a few values, so that slots hold many keys.
     */
    private record Key(int id, int hashes) {

        @Override
        public boolean equals(final Object other) {
            return other instanceof final Key key && key.id == this.id;
        }

        @Override
        public int hashCode() {
            return this.id % this.hashes;
        }
    }
}
