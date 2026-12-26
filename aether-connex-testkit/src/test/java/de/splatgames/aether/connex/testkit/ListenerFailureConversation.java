package de.splatgames.aether.connex.testkit;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.connection.ListenerFactory;
import de.splatgames.aether.connex.api.registry.Protocol;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowable;

// A listener that throws - an assertion inside it that does not hold, or any other exception - has to
// fail the test at every tier. Before 0.1.1 it did at none: the embedded tier caught and dropped it,
// and the other two left it to Netty's log. A refusal by the framework itself stays quiet, because a
// test provokes it on purpose.
interface ListenerFailureConversation {

    void connect(@NotNull Protocol protocol,
                 @NotNull ListenerFactory acceptorListeners,
                 @NotNull ListenerFactory initiatorListeners,
                 int maxFrameLength);

    @NotNull Connection acceptorSide();

    @NotNull Connection initiatorSide();

    void awaitUntil(@NotNull BooleanSupplier condition);

    // Each tier's subclass forwards to its own closeTheTier(), which is protected and final.
    void closeTier();

    @Test
    default void anAssertionThatFailsInsideAListenerFailsTheTest() {
        final AssertionError deliberate = new AssertionError("expected: <south> but was: <north>");
        final Throwable surfaced = surfacedFrom(packet -> {
            throw deliberate;
        });

        assertThat(surfaced)
                .as("the failed assertion reaches the test as itself, from closeTheTier() at the latest, or "
                        + "as the cause of the wait it made fail")
                .satisfiesAnyOf(
                        raised -> assertThat(raised).isSameAs(deliberate),
                        raised -> assertThat(raised).hasCauseReference(deliberate));
    }

    @Test
    default void anExceptionThrownByAListenerFailsTheTest() {
        final IllegalStateException deliberate = new IllegalStateException("This listener fails on purpose.");
        final Throwable surfaced = surfacedFrom(packet -> {
            throw deliberate;
        });

        assertThat(surfaced)
                .satisfiesAnyOf(
                        raised -> assertThat(raised).isSameAs(deliberate),
                        raised -> assertThat(raised).hasCauseReference(deliberate));
    }

    @Test
    default void aFailureIsRaisedOnceSoASecondCloseIsQuiet() {
        final Throwable surfaced = surfacedFrom(packet -> {
            throw new IllegalStateException("This listener fails on purpose.");
        });
        assertThat(surfaced).isNotNull();

        assertThatCode(this::closeTier).doesNotThrowAnyException();
    }

    @Test
    default void aPacketTheFrameworkRefusesDoesNotFailTheTest() {
        final AtomicBoolean ended = new AtomicBoolean();
        connect(GreetingConversation.brokenProtocol(),
                (phase, connection) -> {
                    connection.onClose(closed -> ended.set(true));
                    return (GreetingConversation.BogusListener) packet -> {
                    };
                },
                (phase, connection) -> new de.splatgames.aether.connex.api.packet.PacketListener() {
                },
                GreetingConversation.MAX_FRAME_LENGTH);

        initiatorSide().send(new GreetingConversation.Bogus());
        awaitUntil(ended::get);

        assertThatCode(this::closeTier)
                .as("a ProtocolViolationException is the framework refusing what the test sent on purpose")
                .doesNotThrowAnyException();
    }

    private Throwable surfacedFrom(final @NotNull GreetingConversation.HelloListener failing) {
        final AtomicBoolean ended = new AtomicBoolean();
        connect(GreetingConversation.protocol(),
                (phase, connection) -> {
                    connection.onClose(closed -> ended.set(true));
                    return new Failing(failing);
                },
                GreetingConversation.listening(new GreetingConversation.Heard()),
                GreetingConversation.MAX_FRAME_LENGTH);

        initiatorSide().send(new GreetingConversation.Hello("north"));

        return catchThrowable(() -> {
            awaitUntil(ended::get);
            closeTier();
        });
    }

    final class Failing implements GreetingConversation.HelloListener, GreetingConversation.GreetingListener {

        private final GreetingConversation.HelloListener delegate;

        Failing(final @NotNull GreetingConversation.HelloListener delegate) {
            this.delegate = delegate;
        }

        @Override
        public void onHello(final @NotNull GreetingConversation.Hello packet) {
            this.delegate.onHello(packet);
        }

        @Override
        public void onGreeting(final @NotNull GreetingConversation.Greeting packet) {
        }
    }
}
