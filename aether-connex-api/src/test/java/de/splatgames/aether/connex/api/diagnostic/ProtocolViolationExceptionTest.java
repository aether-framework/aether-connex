package de.splatgames.aether.connex.api.diagnostic;

import de.splatgames.aether.connex.api.protocol.PacketContext;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * A violation names the code it was raised with, and the packet it was raised for when there is one.
 *
 * <p>The phase, the direction and the packet id travel as one optional value rather than as three
 * accessors, because a violation raised before dispatch has none of the three and an accessor that
 * throws under some conditions is a trap for every caller. The two cases are told apart by the one
 * accessor, never by reading the message.
 */
class ProtocolViolationExceptionTest {

    private static final DiagnosticCode CODE = new DiagnosticCode(4100);

    /**
     * {@link Object#getClass()} and friends are not this class's accessors, and
     * {@code printStackTrace()} writes to {@code System.err} rather than answering a question, so
     * neither belongs in a sweep over "every accessor".
     */
    private static final Set<String> NOT_AN_ACCESSOR = Set.of("printStackTrace");

    @Test
    void aViolationRaisedAfterDispatchCarriesThePhaseTheDirectionAndThePacketId() {
        final ProtocolViolationException violation = new ProtocolViolationException(CODE,
                "A packet arrived in a phase it is not registered in.",
                PhaseId.of("login"), PacketDirection.TO_ACCEPTOR, 7);

        assertThat(violation.code()).isEqualTo(CODE);
        assertThat(violation.context()).contains(
                new PacketContext(PhaseId.of("login"), PacketDirection.TO_ACCEPTOR, 7));
    }

    @Test
    void aViolationRaisedBeforeAPacketIsKnownCarriesNoContextAtAll() {
        final ProtocolViolationException violation = new ProtocolViolationException(CODE,
                "A VarInt did not terminate within its limit.");

        assertThat(violation.code()).isEqualTo(CODE);
        assertThat(violation.context()).isEmpty();
    }

    @Test
    void theSameAccessorTellsAViolationThatKnowsItsPacketApartFromOneThatDoesNot() {
        final ProtocolViolationException known = new ProtocolViolationException(CODE,
                "A packet arrived in a phase it is not registered in.",
                PhaseId.of("login"), PacketDirection.TO_ACCEPTOR, 7);
        final ProtocolViolationException unknown = new ProtocolViolationException(CODE,
                "A VarInt did not terminate within its limit.");

        assertThat(known.context().isPresent()).isNotEqualTo(unknown.context().isPresent());
    }

    @Test
    void noAccessorOnAViolationWithoutAContextThrows() {
        // "One accessor tells the two cases apart, and there is no accessor that throws" is the
        // deciding argument for this shape. A phase()/direction()/packetId() that threw
        // IllegalStateException on a no-context instance would leave every test above green while
        // breaking the one promise this class exists to keep - so this sweeps the actual public
        // surface rather than the three accessors this file happens to call today.
        final ProtocolViolationException noContext = new ProtocolViolationException(CODE,
                "A VarInt did not terminate within its limit.");

        for (final Method method : ProtocolViolationException.class.getMethods()) {
            if (method.getParameterCount() != 0
                    || method.getDeclaringClass() == Object.class
                    || NOT_AN_ACCESSOR.contains(method.getName())) {
                continue;
            }
            assertThatCode(() -> method.invoke(noContext))
                    .as("calling %s() on a violation raised without a context", method.getName())
                    .doesNotThrowAnyException();
        }
    }

    @Test
    void theMessageIsSelfContainedSoOneLogLineIsEnoughToActOn() {
        final ProtocolViolationException violation = new ProtocolViolationException(CODE,
                "A packet arrived in a phase it is not registered in.",
                PhaseId.of("login"), PacketDirection.TO_INITIATOR, 7);

        assertThat(violation).hasMessage("AC4100 A packet arrived in a phase it is not registered in. "
                + "(phase login, TO_INITIATOR, packet id 7)");
    }

    @Test
    void theMessageOfAViolationWithoutAContextStopsAfterItsSentence() {
        final ProtocolViolationException violation = new ProtocolViolationException(CODE,
                "A VarInt did not terminate within its limit.");

        assertThat(violation)
                .hasMessage("AC4100 A VarInt did not terminate within its limit.");
    }

    @Test
    void theMessageOfAViolationWithoutAContextNamesNoPlaceholderPhaseDirectionOrPacketId() {
        final ProtocolViolationException violation = new ProtocolViolationException(CODE,
                "A VarInt did not terminate within its limit.");

        assertThat(violation.getMessage())
                .doesNotContain("phase", "packet id", "unknown", "-1", "(");
    }

    @Test
    void aViolationWithABlankMessageIsRefused() {
        assertThatThrownBy(() -> new ProtocolViolationException(CODE,
                "   ", PhaseId.of("login"), PacketDirection.TO_ACCEPTOR, 7))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must not be blank");
    }

    @Test
    void aViolationWithoutAContextAndWithABlankMessageIsRefused() {
        assertThatThrownBy(() -> new ProtocolViolationException(CODE, "   "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must not be blank");
    }

    @Test
    void aViolationWithoutAMessageIsRefused() {
        assertThatThrownBy(() -> new ProtocolViolationException(CODE,
                null, PhaseId.of("login"), PacketDirection.TO_ACCEPTOR, 7))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("message");
    }

    @Test
    void aViolationWithoutACodeIsRefused() {
        assertThatThrownBy(() -> new ProtocolViolationException(
                null, "Something went wrong.", PhaseId.of("login"), PacketDirection.TO_ACCEPTOR, 7))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("code");
    }

    @Test
    void aViolationWithoutAPhaseIsRefused() {
        assertThatThrownBy(() -> new ProtocolViolationException(CODE,
                "Something went wrong.", null, PacketDirection.TO_ACCEPTOR, 7))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("phase");
    }

    @Test
    void aViolationWithoutADirectionIsRefused() {
        assertThatThrownBy(() -> new ProtocolViolationException(CODE,
                "Something went wrong.", PhaseId.of("login"), null, 7))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("direction");
    }

    @Test
    void aViolationCanCarryTheFailureThatRevealedIt() {
        final RuntimeException cause = new RuntimeException("ran out of readable bytes");

        final ProtocolViolationException violation = new ProtocolViolationException(CODE,
                "A VarInt did not terminate within its limit.",
                PhaseId.of("login"), PacketDirection.TO_ACCEPTOR, 7, cause);

        assertThat(violation.getCause()).isSameAs(cause);
        assertThat(violation.code()).isEqualTo(CODE);
    }

    @Test
    void aViolationWithoutAContextCanAlsoCarryTheFailureThatRevealedIt() {
        final RuntimeException cause = new RuntimeException("ran out of readable bytes");

        final ProtocolViolationException violation = new ProtocolViolationException(CODE,
                "A VarInt did not terminate within its limit.", cause);

        assertThat(violation.getCause()).isSameAs(cause);
        assertThat(violation.context()).isEmpty();
    }

    @Test
    void aViolationConstructedWithoutACauseHasNone() {
        final ProtocolViolationException violation = new ProtocolViolationException(CODE,
                "A packet arrived in a phase it is not registered in.",
                PhaseId.of("login"), PacketDirection.TO_ACCEPTOR, 7);

        assertThat(violation.getCause()).isNull();
    }

    @Test
    void theCauseConstructorRefusesANullCauseRatherThanAcceptingItAsNoCause() {
        // The five-argument constructor above is the spelling for "no cause": it leaves the cause
        // unset so initCause still works. This constructor accepting null as well would give
        // getCause() == null two different meanings that behave differently the moment something
        // calls initCause, so it is refused here instead.
        assertThatThrownBy(() -> new ProtocolViolationException(CODE,
                "A VarInt did not terminate within its limit.",
                PhaseId.of("login"), PacketDirection.TO_ACCEPTOR, 7, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("cause");
    }

    @Test
    void theCauseConstructorWithoutAContextAlsoRefusesANullCause() {
        assertThatThrownBy(() -> new ProtocolViolationException(CODE,
                "A VarInt did not terminate within its limit.", (Throwable) null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("cause");
    }

    @Test
    void aViolationConstructedWithoutACauseStillAcceptsInitCause() {
        final ProtocolViolationException violation = new ProtocolViolationException(CODE,
                "A packet arrived in a phase it is not registered in.",
                PhaseId.of("login"), PacketDirection.TO_ACCEPTOR, 7);
        final RuntimeException cause = new RuntimeException("ran out of readable bytes");

        violation.initCause(cause);

        assertThat(violation.getCause()).isSameAs(cause);
    }
}
