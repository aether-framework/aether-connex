package de.splatgames.aether.connex.testkit;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.testkit.GreetingConversation.Heard;
import de.splatgames.aether.connex.testkit.GreetingConversation.Hello;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SocketTierTest {

    @Test
    void theListeningEndBindsAPortTheOperatingSystemChoseAndTheConversationRunsOverThatPort() {
        final Tier tier = new Tier();
        final Heard heard = new Heard();
        try {
            tier.connect(GreetingConversation.protocol(), GreetingConversation.answering(),
                    GreetingConversation.listening(heard), GreetingConversation.MAX_FRAME_LENGTH);
            tier.initiatorSide().send(new Hello("ada"));
            tier.awaitUntil(() -> !heard.names().isEmpty());

            assertThat(tier.boundPort())
                    .as("port zero is what was asked for and never what was bound")
                    .isPositive();
            assertThat(((InetSocketAddress) tier.initiatorSide().remoteAddress()).getPort())
                    .as("and the packet really did cross the port that was reported")
                    .isEqualTo(tier.boundPort());
        } finally {
            tier.closeTheTier();
        }
    }

    @Test
    void twoTiersRunningAtOnceBindDifferentPortsBecauseNeitherOfThemNamesOne() {
        final Tier first = new Tier();
        final Tier second = new Tier();
        try {
            first.connect(GreetingConversation.protocol(), GreetingConversation.answering(),
                    GreetingConversation.listening(new Heard()), GreetingConversation.MAX_FRAME_LENGTH);
            second.connect(GreetingConversation.protocol(), GreetingConversation.answering(),
                    GreetingConversation.listening(new Heard()), GreetingConversation.MAX_FRAME_LENGTH);

            assertThat(first.boundPort())
                    .as("a fixed port would make the second of two runs fail on the first one's socket")
                    .isNotEqualTo(second.boundPort());
        } finally {
            try {
                first.closeTheTier();
            } finally {
                second.closeTheTier();
            }
        }
    }

    @Test
    void theBoundPortIsRefusedBeforeAConnectRatherThanAnsweredWithZero() {
        final Tier tier = new Tier();
        try {
            assertThatThrownBy(tier::boundPort)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("no connection yet");
        } finally {
            tier.closeTheTier();
        }
    }

    @Test
    void aSecondConnectIsRefusedSoTheConnectionsATestHoldsStayTheOnesItsPacketsTravelOver() {
        final Tier tier = new Tier();
        final Heard heard = new Heard();
        try {
            tier.connect(GreetingConversation.protocol(), GreetingConversation.answering(),
                    GreetingConversation.listening(heard), GreetingConversation.MAX_FRAME_LENGTH);
            final Connection first = tier.acceptorSide();

            assertThatThrownBy(() -> tier.connect(GreetingConversation.protocol(),
                    GreetingConversation.answering(), GreetingConversation.listening(heard),
                    GreetingConversation.MAX_FRAME_LENGTH))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("already connected");
            assertThat(tier.acceptorSide()).isSameAs(first);
        } finally {
            tier.closeTheTier();
        }
    }

    @Test
    void askingForAConnectionBeforeConnectIsRefusedRatherThanAnsweredWithNothing() {
        final Tier tier = new Tier();
        try {
            assertThatThrownBy(tier::acceptorSide)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("no connection yet");
            assertThatThrownBy(tier::initiatorSide)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("no connection yet");
        } finally {
            tier.closeTheTier();
        }
    }

    // Driven by hand rather than extended, because two of these have to be open at once for the
    // ports of two tiers to be compared at all.
    private static final class Tier extends SocketProtocolTest {
    }
}
