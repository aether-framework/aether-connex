package de.splatgames.aether.connex.testkit;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.DispatchMode;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseAttributes;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

// closeTheTier() used to call
// finishAndReleaseAll() on both ends before stopOffloadedDelivery(), so an offloaded listener whose
// failure had not yet reached the pipeline by the time finishAndReleaseAll() ran was never reported -
// finishAndReleaseAll() only raises what is already recorded when it runs, and EmbeddedProtocolTest's
// own javadoc promises the opposite. This class is a listener slow enough that it would lose that
// race under the old order, proving stopOffloadedDelivery() now runs first.
class EmbeddedTierOffloadedListenerFailureTest extends EmbeddedProtocolTest {

    private static final PhaseId PLAY = PhaseId.of("play");

    private static final int HELLO_ID = 0x00;

    private static final int MAX_FRAME_LENGTH = 1024;

    private static final int LARGEST_NAME = 64;

    private static final long LISTENER_DELAY_MILLIS = 200L;

    @Test
    void closeTheTierReportsAnOffloadedListenerThatFailedAfterAShortDelay() {
        connect(offloadedProtocol(), (phase, connection) -> new SlowFailingListener(),
                (phase, connection) -> new SlowFailingListener(), MAX_FRAME_LENGTH);

        initiatorSide().send(new Hello("ada"));

        assertThatThrownBy(this::closeTheTier)
                .as("a listener of an offloaded phase that fails after closeTheTier() has already "
                        + "begun must still be reported rather than silently swallowed, exactly as "
                        + "an immediate failure already is")
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("deliberately fails");
    }

    private static @NotNull Protocol offloadedProtocol() {
        return new PacketRegistry()
                .declarePhase(PLAY, PhaseAttributes.defaults().withDispatchMode(DispatchMode.ORDERED_OFFLOAD))
                .declareInitialPhase(PLAY)
                .register(PLAY, PacketDirection.TO_ACCEPTOR, HELLO_ID,
                        Hello.class, HelloListener.class, new HelloCodec())
                .build();
    }

    interface HelloListener extends PacketListener {

        void onHello(@NotNull Hello packet);
    }

    record Hello(@NotNull String name) implements Packet<HelloListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            buffer.writeString(this.name);
        }

        @Override
        public void handle(final @NotNull HelloListener listener) {
            listener.onHello(this);
        }
    }

    record HelloCodec() implements Codec<Hello> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Hello value) {
            value.write(buffer);
        }

        @Override
        public @NotNull Hello decode(final @NotNull PacketBuffer buffer) {
            return new Hello(buffer.readString(LARGEST_NAME));
        }
    }

    private static final class SlowFailingListener implements HelloListener {

        @Override
        public void onHello(final @NotNull Hello packet) {
            try {
                Thread.sleep(LISTENER_DELAY_MILLIS);
            } catch (final InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Interrupted while deliberately delaying.", interrupted);
            }
            throw new RuntimeException("This listener deliberately fails, after a delay.");
        }
    }
}
