package de.splatgames.aether.connex.api.protocol;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Three answers to a packet no phase expected, closing when nobody said, and a callback whose
 * failure is passed on rather than absorbed.
 *
 * <p>What the value can be asked here is what it is: which case, which default, and what
 * {@link UnexpectedPacketPolicy.Custom#handle(PacketContext)} does with the callback it holds.
 * Whether a dispatcher honors the answer - that no case ever reaches a listener, and that a
 * throwing callback cannot leave a connection reading the next packet as though nothing had
 * happened - is proven where a dispatcher exists, because nothing in this package has a connection
 * to close or a listener to withhold a packet from.
 */
class UnexpectedPacketPolicyTest {

    private static final PacketContext CONTEXT =
            new PacketContext(PhaseId.of("login"), PacketDirection.TO_ACCEPTOR, 7);

    @Test
    void closingIsWhatAPhaseGetsWhenItNamesNoPolicy() {
        assertThat(UnexpectedPacketPolicy.defaultPolicy())
                .isInstanceOf(UnexpectedPacketPolicy.Close.class)
                .isSameAs(UnexpectedPacketPolicy.close());
    }

    @Test
    void theDefaultIsNeitherDroppingNorACallback() {
        assertThat(UnexpectedPacketPolicy.defaultPolicy())
                .isNotInstanceOf(UnexpectedPacketPolicy.Drop.class)
                .isNotInstanceOf(UnexpectedPacketPolicy.Custom.class);
    }

    @Test
    void thereIsOneClosingPolicyAndOneDroppingPolicy() {
        assertThat(UnexpectedPacketPolicy.close()).isSameAs(UnexpectedPacketPolicy.close());
        assertThat(UnexpectedPacketPolicy.drop()).isSameAs(UnexpectedPacketPolicy.drop());
        assertThat(UnexpectedPacketPolicy.close()).isNotSameAs(UnexpectedPacketPolicy.drop());
    }

    @Test
    void everyPolicyIsMatchedByASwitchThatDeclaresNoDefaultBranch() {
        assertThat(name(UnexpectedPacketPolicy.close())).isEqualTo("close");
        assertThat(name(UnexpectedPacketPolicy.drop())).isEqualTo("drop");
        assertThat(name(UnexpectedPacketPolicy.custom(context -> {
        }))).isEqualTo("custom");
    }

    @Test
    void eachPolicyNamesItselfTheWayARejectionLogLineWouldQuoteIt() {
        assertThat(UnexpectedPacketPolicy.close()).hasToString("close");
        assertThat(UnexpectedPacketPolicy.drop()).hasToString("drop");
        assertThat(UnexpectedPacketPolicy.custom(context -> {
        })).hasToString("custom");
    }

    @Test
    void aCustomPolicyWithoutACallbackIsRefused() {
        assertThatThrownBy(() -> UnexpectedPacketPolicy.custom(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("callback");
    }

    @Test
    void aCustomPolicyHandsThePacketContextToItsCallbackAndNothingElse() {
        final AtomicReference<PacketContext> seen = new AtomicReference<>();
        final UnexpectedPacketPolicy.Custom policy = customPolicy(seen::set);

        policy.handle(CONTEXT);

        assertThat(seen).hasValue(CONTEXT);
    }

    @Test
    void aCustomPolicyHandedNoContextIsRefusedBeforeTheCallbackRuns() {
        final AtomicReference<PacketContext> seen = new AtomicReference<>();
        final UnexpectedPacketPolicy.Custom policy = customPolicy(seen::set);

        assertThatThrownBy(() -> policy.handle(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("context");
        assertThat(seen).hasNullValue();
    }

    @Test
    void anExceptionFromACustomCallbackLeavesTheCaseThatInvokedItUnchanged() {
        final IllegalStateException refused = new IllegalStateException("the callback gave up");
        final UnexpectedPacketPolicy.Custom policy = customPolicy(context -> {
            throw refused;
        });

        assertThatThrownBy(() -> policy.handle(CONTEXT))
                .isSameAs(refused)
                .hasMessage("the callback gave up")
                .hasNoCause();
    }

    @Test
    void anErrorFromACustomCallbackIsNotSwallowedEither() {
        final StackOverflowError exhausted = new StackOverflowError("the callback recursed");
        final UnexpectedPacketPolicy.Custom policy = customPolicy(context -> {
            throw exhausted;
        });

        assertThatThrownBy(() -> policy.handle(CONTEXT)).isSameAs(exhausted);
    }

    @Test
    void twoCustomPoliciesWrappingTheSameCallbackAreEqual() {
        final UnexpectedPacketPolicy.Callback callback = context -> {
        };

        assertThat(UnexpectedPacketPolicy.custom(callback))
                .isEqualTo(UnexpectedPacketPolicy.custom(callback))
                .hasSameHashCodeAs(UnexpectedPacketPolicy.custom(callback));
    }

    @Test
    void twoCustomPoliciesWrappingDifferentCallbacksAreNotEqual() {
        final UnexpectedPacketPolicy.Callback first = context -> {
        };
        final UnexpectedPacketPolicy.Callback second = context -> {
        };

        assertThat(UnexpectedPacketPolicy.custom(first)).isNotEqualTo(UnexpectedPacketPolicy.custom(second));
    }

    @Test
    void aCustomPolicyIsNotEqualToACloseOrADropPolicy() {
        final UnexpectedPacketPolicy.Callback callback = context -> {
        };

        assertThat(UnexpectedPacketPolicy.custom(callback))
                .isNotEqualTo(UnexpectedPacketPolicy.close())
                .isNotEqualTo(UnexpectedPacketPolicy.drop());
    }

    @Test
    void aCallbackThatThrowsOnceStillRunsOnTheNextPacketTheSamePolicyIsAskedAbout() {
        final AtomicReference<PacketContext> seen = new AtomicReference<>();
        final UnexpectedPacketPolicy.Custom policy = customPolicy(context -> {
            if (context.packetId() == 7) {
                throw new IllegalStateException("the callback gave up");
            }
            seen.set(context);
        });

        assertThatThrownBy(() -> policy.handle(CONTEXT)).isInstanceOf(IllegalStateException.class);
        final PacketContext next = new PacketContext(PhaseId.of("login"), PacketDirection.TO_ACCEPTOR, 8);
        policy.handle(next);

        assertThat(seen).hasValue(next);
    }

    /**
     * The {@code switch} declares no {@code default} branch, so it compiles only while the sealed
     * interface has exactly these three permitted cases. A fourth stops this file compiling, which is
     * a stronger statement than any assertion could make.
     */
    private static String name(final UnexpectedPacketPolicy policy) {
        return switch (policy) {
            case UnexpectedPacketPolicy.Close ignored -> "close";
            case UnexpectedPacketPolicy.Drop ignored -> "drop";
            case UnexpectedPacketPolicy.Custom ignored -> "custom";
        };
    }

    private static UnexpectedPacketPolicy.Custom customPolicy(final UnexpectedPacketPolicy.Callback callback) {
        final UnexpectedPacketPolicy policy = UnexpectedPacketPolicy.custom(callback);

        assertThat(policy).isInstanceOf(UnexpectedPacketPolicy.Custom.class);
        return (UnexpectedPacketPolicy.Custom) policy;
    }
}
