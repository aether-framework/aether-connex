package de.splatgames.aether.connex.core.internal;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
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

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

// A codec cannot know which packet it is reading, so a violation raised inside decode carries no
// context. The dispatcher that called decode knows the phase, the direction and the id, and adds
// them, with the same code and the original violation as the cause.
class ADecodeViolationNamesThePacketTest {

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final int NAME_ID = 0x05;

    private static final int NUMBERS_ID = 0x06;

    private static final int CONTEXT_ID = 0x07;

    private static final int LARGEST_NAME = 32;

    private static final int MOST_NUMBERS = 2;

    @Test
    void aBufferReadThatRefusesAFieldNamesThePhaseTheDirectionAndTheIdOfThePacket() {
        final ByteBuf frame = Unpooled.directBuffer();
        final PacketBuffer buffer = PacketBuffer.wrapping(frame);
        buffer.writeVarInt(NAME_ID);
        buffer.writeString("a".repeat(LARGEST_NAME + 1));

        final ProtocolViolationException violation = refusalOf(frame);

        assertThat(violation.code()).isEqualTo(Diagnostics.LENGTH_EXCEEDS_LIMIT);
        assertThat(violation.context()).contains(new PacketContext(LOGIN, PacketDirection.TO_ACCEPTOR, NAME_ID));
        assertThat(violation.getMessage())
                .as("the code once, the codec's own sentence, and the packet")
                .startsWith(Diagnostics.LENGTH_EXCEEDS_LIMIT.id() + " ")
                .doesNotContain(Diagnostics.LENGTH_EXCEEDS_LIMIT.id() + " " + Diagnostics.LENGTH_EXCEEDS_LIMIT.id())
                .contains(String.valueOf(LARGEST_NAME + 1))
                .endsWith("(" + new PacketContext(LOGIN, PacketDirection.TO_ACCEPTOR, NAME_ID) + ")");
        assertThat(violation.getCause())
                .as("the violation the buffer raised is kept as the cause")
                .isInstanceOf(ProtocolViolationException.class)
                .satisfies(cause -> assertThat(((ProtocolViolationException) cause).context()).isEmpty());
    }

    @Test
    void aCombinatorThatRefusesAValueNamesThePacketToo() {
        final ByteBuf frame = Unpooled.directBuffer();
        final PacketBuffer buffer = PacketBuffer.wrapping(frame);
        buffer.writeVarInt(NUMBERS_ID);
        buffer.writeVarInt(MOST_NUMBERS + 1);

        final ProtocolViolationException violation = refusalOf(frame);

        assertThat(violation.code()).isEqualTo(Diagnostics.ELEMENT_COUNT_EXCEEDS_LIMIT);
        assertThat(violation.context())
                .contains(new PacketContext(LOGIN, PacketDirection.TO_ACCEPTOR, NUMBERS_ID));
    }

    @Test
    void aViolationThatAlreadyNamesAPacketIsPassedOnAsItWas() {
        final ByteBuf frame = Unpooled.directBuffer();
        PacketBuffer.wrapping(frame).writeVarInt(CONTEXT_ID);

        final ProtocolViolationException violation = refusalOf(frame);

        assertThat(violation).isSameAs(OwnContextCodec.RAISED);
    }

    private static @NotNull ProtocolViolationException refusalOf(final @NotNull ByteBuf frame) {
        final Protocol protocol = protocol();
        final ProtocolTable table = ProtocolTables.of(protocol);
        final PacketListener[] listeners = {new Recorder()};
        final EmbeddedChannel channel = new EmbeddedChannel(
                new PacketDispatcher(table, protocol, PacketDirection.TO_ACCEPTOR, listeners, LOGIN));
        try {
            channel.pipeline().fireChannelRead(frame);
            try {
                channel.checkException();
            } catch (final ProtocolViolationException refused) {
                assertThat(channel.isOpen()).as("the connection was ended").isFalse();
                assertThat(frame.refCnt()).as("the frame was released").isZero();
                return refused;
            }
            throw new AssertionError("The dispatcher reported no violation.");
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    private static @NotNull Protocol protocol() {
        return new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, NAME_ID, Name.class, NameListener.class,
                        new NameCodec())
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, NUMBERS_ID, Numbers.class, NumbersListener.class,
                        new NumbersCodec())
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, CONTEXT_ID, OtherName.class, NameListener.class,
                        new OwnContextCodec())
                .build();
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

    record OtherName(@NotNull String name) implements Packet<NameListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            buffer.writeString(this.name);
        }

        @Override
        public void handle(final @NotNull NameListener listener) {
            listener.onName(new Name(this.name));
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

    static final class OwnContextCodec implements Codec<OtherName> {

        static final ProtocolViolationException RAISED = new ProtocolViolationException(
                Diagnostics.LENGTH_EXCEEDS_LIMIT, "This codec names the packet itself.",
                PhaseId.of("elsewhere"), PacketDirection.TO_INITIATOR, 99);

        @Override
        public @NotNull OtherName decode(final @NotNull PacketBuffer buffer) {
            throw RAISED;
        }

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull OtherName value) {
            buffer.writeString(value.name());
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
