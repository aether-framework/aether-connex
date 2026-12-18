package de.splatgames.aether.connex.api.diagnostic;

import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InvalidObjectException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/**
 * Both error families round-trip through Java serialization, and a stream that bypassed the
 * validation a public factory applies is rejected on the way back in rather than trusted.
 *
 * <p>{@link PhaseId} and {@link ProtocolDefinitionException} are plain classes rather than records,
 * so the JVM runs no constructor for either on the deserialization path and every check their public
 * factories apply would otherwise be bypassed by a hand-edited stream. The tests below reproduce that
 * by building an instance reflectively, past the same validation, and serializing it.
 */
class SerializationTest {

    @Test
    void aProtocolViolationExceptionRoundTripsThroughSerialization() throws Exception {
        final ProtocolViolationException original = new ProtocolViolationException(
                new DiagnosticCode(4100), "A packet arrived in a phase it is not registered in.",
                PhaseId.of("login"), PacketDirection.TO_ACCEPTOR, 7);

        final ProtocolViolationException restored = roundTrip(original);

        assertThat(restored.code()).isEqualTo(original.code());
        assertThat(restored.context()).isEqualTo(original.context());
        assertThat(restored.getMessage()).isEqualTo(original.getMessage());
    }

    @Test
    void aProtocolViolationExceptionThatKnowsNoPacketRoundTripsAndStillKnowsNone() throws Exception {
        final ProtocolViolationException original = new ProtocolViolationException(
                new DiagnosticCode(2000), "A VarInt did not terminate within its limit.");

        final ProtocolViolationException restored = roundTrip(original);

        assertThat(restored.code()).isEqualTo(original.code());
        assertThat(restored.context()).isEmpty();
        assertThat(restored.getMessage()).isEqualTo(original.getMessage());
    }

    @Test
    void aProtocolViolationExceptionBuiltWithACauseRoundTripsThroughSerializationWithItsCause()
            throws Exception {
        final RuntimeException cause = new RuntimeException("ran out of readable bytes");
        final ProtocolViolationException original = new ProtocolViolationException(
                new DiagnosticCode(4100), "A VarInt did not terminate within its limit.",
                PhaseId.of("login"), PacketDirection.TO_ACCEPTOR, 7, cause);

        final ProtocolViolationException restored = roundTrip(original);

        assertThat(restored.code()).isEqualTo(original.code());
        assertThat(restored.context()).isEqualTo(original.context());
        assertThat(restored.getMessage()).isEqualTo(original.getMessage());
        assertThat(restored.getCause()).isNotNull();
        assertThat(restored.getCause().getMessage()).isEqualTo(cause.getMessage());
    }

    @Test
    void aProtocolDefinitionExceptionRoundTripsThroughSerialization() throws Exception {
        final CollectedProblems problems = new CollectedProblems();
        problems.report(new DiagnosticCode(4001), "Packet id 7 is registered twice.",
                "Give the second packet a different id.");
        final ProtocolDefinitionException original =
                catchThrowableOfType(ProtocolDefinitionException.class, problems::throwIfAny);

        assertThat(original).isNotNull();
        final ProtocolDefinitionException restored = roundTrip(original);

        assertThat(restored.problems()).hasSize(1);
        assertThat(restored.problems().getFirst().code()).isEqualTo(original.problems().getFirst().code());
        assertThat(restored.problems().getFirst().description())
                .isEqualTo(original.problems().getFirst().description());
        assertThat(restored.problems().getFirst().action())
                .isEqualTo(original.problems().getFirst().action());
        assertThat(restored.problems().getFirst().location())
                .isEqualTo(original.problems().getFirst().location());
        assertThat(restored.getMessage()).isEqualTo(original.getMessage());
    }

    @Test
    void deserializingAPhaseIdWhoseNameContainsWhitespaceIsRefused() throws Exception {
        final PhaseId bypassed = constructPhaseIdBypassingValidation("login phase");
        final byte[] bytes = serialize(bypassed);

        assertThatThrownBy(() -> deserialize(bytes))
                .isInstanceOf(InvalidObjectException.class)
                .hasMessageContaining("whitespace");
    }

    @Test
    void deserializingAPhaseIdWhoseNameIsNullIsRefused() throws Exception {
        final PhaseId bypassed = constructPhaseIdBypassingValidation(null);
        final byte[] bytes = serialize(bypassed);

        assertThatThrownBy(() -> deserialize(bytes))
                .isInstanceOf(InvalidObjectException.class)
                .hasMessageContaining("null");
    }

    @Test
    void deserializingAProtocolDefinitionExceptionWithNoProblemsIsRefused() throws Exception {
        final ProtocolDefinitionException bypassed =
                tamperProblemsField(List.of());
        final byte[] bytes = serialize(bypassed);

        assertThatThrownBy(() -> deserialize(bytes))
                .isInstanceOf(InvalidObjectException.class)
                .hasMessageContaining("at least one problem");
    }

    @Test
    void deserializingAProtocolDefinitionExceptionWithNullProblemsIsRefused() throws Exception {
        final ProtocolDefinitionException bypassed = tamperProblemsField(null);
        final byte[] bytes = serialize(bypassed);

        assertThatThrownBy(() -> deserialize(bytes))
                .isInstanceOf(InvalidObjectException.class)
                .hasMessageContaining("at least one problem");
    }

    /**
     * Bypasses every check {@link PhaseId#of(String)} applies, which is what a hand-edited stream
     * bypasses too.
     */
    private static PhaseId constructPhaseIdBypassingValidation(final String name)
            throws ReflectiveOperationException {
        final Constructor<PhaseId> constructor = PhaseId.class.getDeclaredConstructor(String.class);
        constructor.setAccessible(true);
        return constructor.newInstance(name);
    }

    /**
     * The field is overwritten after construction rather than passed in: the constructor calls
     * {@code render(problems)} immediately and would raise its own {@link NullPointerException}. The
     * effect on the field is the one an edited byte stream has during {@code defaultReadObject()}.
     */
    private static ProtocolDefinitionException tamperProblemsField(final List<Diagnostic> problems)
            throws ReflectiveOperationException {
        final CollectedProblems collected = new CollectedProblems();
        collected.report(new DiagnosticCode(4001), "Something is wrong.", "Do something about it.");
        final ProtocolDefinitionException instance =
                catchThrowableOfType(ProtocolDefinitionException.class, collected::throwIfAny);

        final Field field = ProtocolDefinitionException.class.getDeclaredField("problems");
        field.setAccessible(true);
        field.set(instance, problems);
        return instance;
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
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(value);
        }
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            return (T) in.readObject();
        }
    }
}
