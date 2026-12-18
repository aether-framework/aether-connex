package de.splatgames.aether.connex.api.protocol;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InvalidObjectException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The three values that identify a packet travel together and render as the fragment a log line
 * quotes, and the type round-trips through Java serialization since it is the field a
 * {@link de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException}, itself
 * {@code Serializable}, holds.
 */
class PacketContextTest {

    @Test
    void aContextWithoutAPhaseIsRefused() {
        assertThatThrownBy(() -> new PacketContext(null, PacketDirection.TO_ACCEPTOR, 7))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("phase");
    }

    @Test
    void aContextWithoutADirectionIsRefused() {
        assertThatThrownBy(() -> new PacketContext(PhaseId.of("login"), null, 7))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("direction");
    }

    @Test
    void aContextRendersAsTheFragmentAViolationMessageQuotes() {
        final PacketContext context =
                new PacketContext(PhaseId.of("login"), PacketDirection.TO_ACCEPTOR, 7);

        assertThat(context).hasToString("phase login, TO_ACCEPTOR, packet id 7");
    }

    @Test
    void twoContextsNamingTheSamePacketAreEqual() {
        assertThat(new PacketContext(PhaseId.of("play"), PacketDirection.TO_INITIATOR, 3))
                .isEqualTo(new PacketContext(PhaseId.of("play"), PacketDirection.TO_INITIATOR, 3));
    }

    @Test
    void twoContextsDifferingOnlyInTheirPacketIdAreNotEqual() {
        assertThat(new PacketContext(PhaseId.of("play"), PacketDirection.TO_INITIATOR, 3))
                .isNotEqualTo(new PacketContext(PhaseId.of("play"), PacketDirection.TO_INITIATOR, 4));
    }

    @Test
    void aPacketContextRoundTripsThroughSerializationOnItsOwn() throws Exception {
        final PacketContext original = new PacketContext(PhaseId.of("login"), PacketDirection.TO_ACCEPTOR, 7);

        final PacketContext restored = roundTrip(original);

        assertThat(restored).isEqualTo(original);
        assertThat(restored).hasToString(original.toString());
    }

    @Test
    void deserializingAPacketContextWithNoPhaseIsRefused() throws Exception {
        final byte[] valid = serialize(new PacketContext(PhaseId.of("login"), PacketDirection.TO_ACCEPTOR, 7));
        final byte[] withNullPhase = nullOutTrailingObjectField(valid);

        assertThatThrownBy(() -> deserialize(withNullPhase))
                .isInstanceOf(InvalidObjectException.class)
                .hasCauseInstanceOf(NullPointerException.class);
    }

    /**
     * Reproduces what an edited byte stream looks like without ever constructing an invalid
     * {@link PacketContext} in this JVM: {@code TC_OBJECT} followed by {@code TC_CLASSDESC} ({@code 0x73}
     * {@code 0x72}) marks a nested object whose class has not been described yet, and the last such
     * marker in a stream from one {@link PacketContext} is where its last field's value begins.
     */
    private static byte[] nullOutTrailingObjectField(final byte[] serialized) {
        final byte objectTag = 0x73;
        final byte classDescTag = 0x72;
        final byte nullTag = 0x70;

        int cut = -1;
        for (int i = 0; i < serialized.length - 1; i++) {
            if (serialized[i] == objectTag && serialized[i + 1] == classDescTag) {
                cut = i;
            }
        }
        assertThat(cut)
                .as("a stream produced by serialize(Object) must contain a nested object's header")
                .isNotNegative();

        final byte[] patched = new byte[cut + 1];
        System.arraycopy(serialized, 0, patched, 0, cut);
        patched[cut] = nullTag;
        return patched;
    }

    private static byte[] serialize(final Object value) throws IOException {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(value);
        }
        return bytes.toByteArray();
    }

    @SuppressWarnings("unchecked")
    private static <T> T deserialize(final byte[] bytes) throws IOException, ClassNotFoundException {
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes))) {
            return (T) in.readObject();
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> T roundTrip(final T value) throws IOException, ClassNotFoundException {
        return deserialize(serialize(value));
    }
}
