package de.splatgames.aether.connex.core.internal;

import com.code_intelligence.jazzer.junit.FuzzTest;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.PacketContext;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.codec.CodecCombinators;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.HexFormat;
import java.util.List;
import java.util.OptionalInt;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;

// Arbitrary bytes as one frame into the dispatcher. Whatever they are, the frame is either delivered
// or refused with a violation, the frame is released, and a violation raised once the id was read and
// found registered names that packet: phase, direction and id.
class PacketDispatchFuzzTest {

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final int NAME_ID = 0x05;

    private static final int NUMBERS_ID = 0x06;

    private static final int LARGEST_NAME = 32;

    private static final int MOST_NUMBERS = 4;

    private static final long SEED = 0x5EED_C0DEL;

    private static final int SEEDED_ROUNDS = 2_000;

    private static final int LONGEST_SEEDED_FRAME = 48;

    private static final Protocol PROTOCOL = new PacketRegistry()
            .declarePhase(LOGIN)
            .declareInitialPhase(LOGIN)
            .register(LOGIN, PacketDirection.TO_ACCEPTOR, NAME_ID, Name.class, NameListener.class, new NameCodec())
            .register(LOGIN, PacketDirection.TO_ACCEPTOR, NUMBERS_ID, Numbers.class, NumbersListener.class,
                    new NumbersCodec())
            .build();

    private static final ProtocolTable TABLE = ProtocolTables.of(PROTOCOL);

    @FuzzTest(maxDuration = "30s")
    void everyFrameIsDeliveredOrRefusedAndARefusedRegisteredPacketIsNamed(final byte @NotNull [] data) {
        dispatchOne(data);
    }

    @Test
    void theRuleHoldsForSeededFramesBuiltAroundTheRegisteredIds() {
        final Random random = new Random(SEED);
        for (int round = 0; round < SEEDED_ROUNDS; round++) {
            final byte[] data = new byte[random.nextInt(LONGEST_SEEDED_FRAME)];
            random.nextBytes(data);
            if (data.length > 0 && random.nextBoolean()) {
                data[0] = (byte) (random.nextBoolean() ? NAME_ID : NUMBERS_ID);
            }
            dispatchOne(data);
        }
    }

    @Test
    void theOracleReadsTheIdTheDispatcherReads() {
        assertThat(registeredIdOf(new byte[] {NAME_ID, 0})).hasValue(NAME_ID);
        assertThat(registeredIdOf(new byte[] {0x2A})).isEmpty();
        assertThat(registeredIdOf(new byte[] {(byte) 0x86, 0x00})).as("not canonical").isEmpty();
        assertThat(registeredIdOf(new byte[0])).isEmpty();
    }

    private static void dispatchOne(final byte @NotNull [] data) {
        final PacketListener[] listeners = {new Recorder()};
        final EmbeddedChannel channel = new EmbeddedChannel(
                new PacketDispatcher(TABLE, PROTOCOL, PacketDirection.TO_ACCEPTOR, listeners, LOGIN));
        final ByteBuf frame = Unpooled.directBuffer(Math.max(1, data.length)).writeBytes(data);
        try {
            channel.pipeline().fireChannelRead(frame);
            assertThat(frame.refCnt()).as("the frame is released for %s", hex(data)).isZero();
            try {
                channel.checkException();
            } catch (final ProtocolViolationException violation) {
                final OptionalInt id = registeredIdOf(data);
                if (id.isPresent()) {
                    assertThat(violation.context())
                            .as("a refused registered packet is named, for %s", hex(data))
                            .contains(new PacketContext(LOGIN, PacketDirection.TO_ACCEPTOR, id.getAsInt()));
                }
            }
        } finally {
            if (frame.refCnt() > 0) {
                frame.release();
            }
            channel.finishAndReleaseAll();
        }
    }

    // The id the dispatcher reads, if the frame starts with a well-formed one that is registered.
    private static @NotNull OptionalInt registeredIdOf(final byte @NotNull [] data) {
        final ByteBuf bytes = Unpooled.wrappedBuffer(data);
        try {
            final int id = PacketBuffer.wrapping(bytes).readVarInt();
            return id == NAME_ID || id == NUMBERS_ID ? OptionalInt.of(id) : OptionalInt.empty();
        } catch (final ProtocolViolationException noId) {
            return OptionalInt.empty();
        } finally {
            bytes.release();
        }
    }

    private static @NotNull String hex(final byte @NotNull [] data) {
        return HexFormat.of().formatHex(data);
    }

    interface NameListener extends PacketListener {

        void onName(@NotNull Name packet);
    }

    interface NumbersListener extends PacketListener {

        void onNumbers(@NotNull Numbers packet);
    }

    record Name(@NotNull String name) implements Packet<NameListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            buffer.writeString(this.name);
        }

        @Override
        public void handle(final @NotNull NameListener listener) {
            listener.onName(this);
        }
    }

    record Numbers(@NotNull List<Integer> values) implements Packet<NumbersListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            NumbersCodec.LIST.encode(buffer, this.values);
        }

        @Override
        public void handle(final @NotNull NumbersListener listener) {
            listener.onNumbers(this);
        }
    }

    static final class NameCodec implements Codec<Name> {

        @Override
        public @NotNull Name decode(final @NotNull PacketBuffer buffer) {
            return new Name(buffer.readString(LARGEST_NAME));
        }

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Name value) {
            buffer.writeString(value.name());
        }
    }

    static final class NumbersCodec implements Codec<Numbers> {

        static final Codec<List<Integer>> LIST =
                CodecCombinators.list(CodecCombinators.declaring(new VarIntCodec(), 1), MOST_NUMBERS);

        @Override
        public @NotNull Numbers decode(final @NotNull PacketBuffer buffer) {
            return new Numbers(LIST.decode(buffer));
        }

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Numbers value) {
            LIST.encode(buffer, value.values());
        }
    }

    static final class VarIntCodec implements Codec<Integer> {

        @Override
        public @NotNull Integer decode(final @NotNull PacketBuffer buffer) {
            return buffer.readVarInt();
        }

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Integer value) {
            buffer.writeVarInt(value);
        }
    }

    static final class Recorder implements NameListener, NumbersListener {

        @Override
        public void onName(final @NotNull Name packet) {
        }

        @Override
        public void onNumbers(final @NotNull Numbers packet) {
        }
    }
}
