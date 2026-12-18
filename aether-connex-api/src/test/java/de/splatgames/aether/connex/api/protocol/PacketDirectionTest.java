package de.splatgames.aether.connex.api.protocol;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * A direction is absolute, so one definition describes both ends of a connection.
 */
class PacketDirectionTest {

    @Test
    void aNameThatIsNotADirectionIsRefusedWithAnIllegalArgumentException() {
        assertThatThrownBy(() -> PacketDirection.valueOf("INBOUND"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("INBOUND");
    }

    @Test
    void theDirectionsAreTheTwoEndsOfOneConnection() {
        assertThat(PacketDirection.values())
                .containsExactly(PacketDirection.TO_ACCEPTOR, PacketDirection.TO_INITIATOR);
    }

    @Test
    void aDirectionIsLookedUpByItsOwnName() {
        assertThat(PacketDirection.valueOf("TO_ACCEPTOR")).isEqualTo(PacketDirection.TO_ACCEPTOR);
        assertThat(PacketDirection.valueOf("TO_INITIATOR")).isEqualTo(PacketDirection.TO_INITIATOR);
    }
}
