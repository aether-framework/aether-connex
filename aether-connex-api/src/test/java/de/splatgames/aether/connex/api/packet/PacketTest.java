package de.splatgames.aether.connex.api.packet;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.buffer.Writable;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufHolder;
import io.netty.buffer.Unpooled;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.io.DataOutput;
import java.io.OutputStream;
import java.io.Serializable;
import java.lang.reflect.Field;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.nio.ByteBuffer;
import java.nio.channels.WritableByteChannel;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The surface a packet is written against, and the one sink it is allowed to write into.
 *
 * <p>Most of this is reflective, because the property worth proving is about methods that do not
 * exist: the buffer's limits are unavoidable only while no second write path is added beside
 * {@link Packet#write(PacketBuffer)}.
 *
 * <p>Every assertion that a sweep found nothing is paired with a fixture the same sweep does flag.
 * An emptiness check whose inspection can never fire is green against any code at all, so a new
 * shape added to {@link #offersAWritePathAroundThePacketBuffer(Method)} needs a matching member on
 * {@link APacketShapeWithItsOwnWritePath}.
 */
class PacketTest {

    /**
     * A {@code byte[]} is handled separately because an array's element type, not the array class, is
     * what identifies it.
     */
    private static final List<Class<?>> BYTE_SINKS = List.of(
            ByteBuf.class, ByteBufHolder.class, ByteBuffer.class, OutputStream.class,
            DataOutput.class, WritableByteChannel.class);

    @Test
    void writeIsTheOnlyWritePathOnTheInterfaceSoTheBuffersLimitsApplyToEveryPacketWritten() {
        assertThat(signaturesOf(Packet.class)).containsExactlyInAnyOrder(
                "void write(de.splatgames.aether.connex.api.buffer.PacketBuffer)",
                "void handle(de.splatgames.aether.connex.api.packet.PacketListener)");
    }

    @Test
    void noMethodOffersARouteAroundThePacketBufferForBytesToLeaveAPacket() {
        final List<String> bypasses = surfaceOf(Packet.class).stream()
                .filter(PacketTest::offersAWritePathAroundThePacketBuffer)
                .map(PacketTest::signatureOf)
                .toList();

        assertThat(bypasses).isEmpty();
    }

    @Test
    void theBypassInspectionActuallyFlagsEveryShapeOfWritePathItIsMeantToCatch() {
        final List<String> flagged = Arrays.stream(APacketShapeWithItsOwnWritePath.class
                        .getDeclaredMethods())
                .filter(PacketTest::offersAWritePathAroundThePacketBuffer)
                .map(Method::getName)
                .toList();

        assertThat(flagged).containsExactlyInAnyOrder(
                "writesIntoARawByteBuf", "writesIntoANioBuffer", "writesIntoAStream",
                "writesIntoADataOutput", "writesIntoAByteBufHolder", "writesIntoAWritableChannel",
                "handsBackTheEncodedBytesItself", "handsBackABufferToWriteInto",
                "handsBackAListOfBuffers", "handsBackNestedListsOfBuffers");
    }

    @Test
    void hasWritableAsItsOneSupertypeSoTheSweepsAboveSeeEveryMethodAPacketInherits() {
        // The sweeps above walk supertypes, so a write(ByteBuf) added to Writable is caught the same
        // way one added here would be. What they cannot catch is a second supertype arriving with a
        // write path of its own under a name nothing reads, which is what pinning the set is for.
        assertThat(Packet.class.getInterfaces()).containsExactly(Writable.class);
        assertThat(Writable.class.getInterfaces()).isEmpty();
    }

    @Test
    void declaresNoFieldThatCouldHandOutAByteSinkOutsideEitherReflectiveSweepAbove() {
        // getDeclaredMethods() alone cannot see a field. An interface field is implicitly public
        // static final, so a `ByteBuf SCRATCH = Unpooled.buffer();` field would hand out a live
        // buffer with every assertion above still green; getFields() is what actually rules that out.
        assertThat(Packet.class.getFields()).isEmpty();
    }

    @Test
    void theFieldInspectionActuallyFlagsAFieldThatWouldHandOutABufferOutsideAnySweep() {
        // Without this, the assertion above that no such field exists would pass just as well
        // against a fixture that could never have one.
        assertThat(APacketShapeWithItsOwnWritePath.class.getFields()).containsExactly(
                fieldNamed(APacketShapeWithItsOwnWritePath.class, "SCRATCH"));
    }

    @Test
    void declaresNoNestedTypeThatCouldSmuggleAWritePathPastTheMethodSweep() {
        assertThat(Packet.class.getDeclaredClasses()).isEmpty();
        assertThat(Writable.class.getDeclaredClasses()).isEmpty();
    }

    @Test
    void theNestedTypeInspectionActuallyFlagsANestedTypeThatCouldSmuggleAWritePath() {
        assertThat(APacketShapeWithItsOwnWritePath.class.getDeclaredClasses())
                .containsExactly(APacketShapeWithItsOwnWritePath.ANestedSmuggler.class);
    }

    @Test
    void theListenerTypeParameterSitsOnTheInterfaceSoAnOverrideCanNarrowItWithoutAnUncheckedCast() {
        final TypeVariable<?>[] onTheInterface = Packet.class.getTypeParameters();
        assertThat(onTheInterface).hasSize(1);
        assertThat(onTheInterface[0].getBounds()).containsExactly(PacketListener.class);

        for (final Method method : Packet.class.getDeclaredMethods()) {
            assertThat(method.getTypeParameters())
                    .as("no method on Packet may declare a type variable of its own: " + method)
                    .isEmpty();
        }
    }

    @Test
    void isNotSealedBecauseAUserDeclaresPacketsInModulesThisOneCannotName() {
        assertThat(Packet.class.isSealed()).isFalse();
    }

    @Test
    void isNotSerializableBecauseAPacketIsBuiltFreshByItsDecoderAndNeverCrossesAJvmBoundaryAsAnObject() {
        assertThat(Serializable.class.isAssignableFrom(Packet.class)).isFalse();
        assertThat(Serializable.class.isAssignableFrom(PacketListener.class)).isFalse();
    }

    @Test
    void aPacketWritesItselfThroughTheBufferAndTheBytesComeBackTheWayItWroteThem() {
        final ByteBuf frame = Unpooled.buffer();
        try {
            final Packet<AnExampleListener> packet = new AnExamplePacket(7);
            packet.write(PacketBuffer.wrapping(frame));

            assertThat(PacketBuffer.wrapping(frame).readVarInt()).isEqualTo(7);
        } finally {
            frame.release();
        }
    }

    @Test
    void aPacketAskingForMoreThanTheBuffersLengthPrefixCanNameIsRefusedAtTheWrite() {
        final ByteBuf frame = Unpooled.buffer();
        try {
            final Packet<AnExampleListener> packet = new AnExamplePacket(2_097_152);

            assertThatThrownBy(() -> packet.write(PacketBuffer.wrapping(frame)))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("2097151");
            assertThat(frame.readableBytes()).isZero();
        } finally {
            frame.release();
        }
    }

    @Test
    void handleReachesTheListenerMethodTheConcretePacketNamesRatherThanAGenericCallback() {
        final RecordingListener listener = new RecordingListener();
        final Packet<AnExampleListener> packet = new AnExamplePacket(41);

        packet.handle(listener);

        assertThat(listener.received).isSameAs(packet);
    }

    private static Field fieldNamed(final Class<?> type, final String name) {
        try {
            return type.getField(name);
        } catch (final NoSuchFieldException e) {
            throw new AssertionError(e);
        }
    }

    /**
     * Catches a sink as a parameter to write into, as a returned buffer, or as a returned array or
     * collection of them at any depth a generic signature can express.
     */
    private static boolean offersAWritePathAroundThePacketBuffer(final Method method) {
        if (typeContainsAByteSink(method.getGenericReturnType())) {
            return true;
        }
        for (final Type parameter : method.getGenericParameterTypes()) {
            if (typeContainsAByteSink(parameter)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isAByteSink(final Class<?> type) {
        if (type.isArray()) {
            return type.getComponentType() == byte.class || isAByteSink(type.getComponentType());
        }
        return BYTE_SINKS.stream().anyMatch(sink -> sink.isAssignableFrom(type));
    }

    /**
     * Recurses through nested {@link ParameterizedType}s (a {@code List<List<ByteBuf>>}),
     * {@link WildcardType} bounds and {@link GenericArrayType}s, not only one level deep.
     */
    private static boolean typeContainsAByteSink(final Type type) {
        if (type instanceof Class<?> classType) {
            return isAByteSink(classType);
        }
        if (type instanceof ParameterizedType parameterized) {
            if (typeContainsAByteSink(parameterized.getRawType())) {
                return true;
            }
            for (final Type argument : parameterized.getActualTypeArguments()) {
                if (typeContainsAByteSink(argument)) {
                    return true;
                }
            }
            return false;
        }
        if (type instanceof WildcardType wildcard) {
            for (final Type bound : wildcard.getUpperBounds()) {
                if (typeContainsAByteSink(bound)) {
                    return true;
                }
            }
            return false;
        }
        if (type instanceof GenericArrayType arrayType) {
            return typeContainsAByteSink(arrayType.getGenericComponentType());
        }
        return false;
    }

    private static List<String> signaturesOf(final Class<?> type) {
        return surfaceOf(type).stream()
                .filter(method -> !method.isSynthetic())
                .map(PacketTest::signatureOf)
                .toList();
    }

    private static List<Method> surfaceOf(final Class<?> type) {
        final List<Method> methods = new ArrayList<>(Arrays.asList(type.getDeclaredMethods()));
        for (final Class<?> supertype : type.getInterfaces()) {
            methods.addAll(surfaceOf(supertype));
        }
        return methods;
    }

    /**
     * Fully qualified throughout, so that two unrelated types sharing a simple name - a fixture's own
     * {@code PacketBuffer} and this module's - cannot be mistaken for one another.
     */
    private static String signatureOf(final Method method) {
        final String parameters = Arrays.stream(method.getParameterTypes())
                .map(Class::getTypeName)
                .collect(Collectors.joining(", "));
        return method.getReturnType().getTypeName() + " " + method.getName() + "(" + parameters + ")";
    }

    /**
     * Exists only so the paired inspection tests have something to flag. Every shape here mirrors a
     * mutation actually applied to {@link Packet} while checking this guard: a public field handing
     * out a live buffer, a nested type, and a doubly-nested collection of buffers, none of which a
     * one-level-deep, {@code Class}-only inspection would have caught.
     */
    @SuppressWarnings("unused")
    private interface APacketShapeWithItsOwnWritePath {

        ByteBuf SCRATCH = Unpooled.buffer();

        void writesIntoARawByteBuf(ByteBuf destination);

        void writesIntoANioBuffer(ByteBuffer destination);

        void writesIntoAStream(OutputStream destination);

        void writesIntoADataOutput(DataOutput destination);

        void writesIntoAByteBufHolder(ByteBufHolder destination);

        void writesIntoAWritableChannel(WritableByteChannel destination);

        byte[] handsBackTheEncodedBytesItself();

        ByteBuf handsBackABufferToWriteInto();

        List<ByteBuf> handsBackAListOfBuffers();

        /**
         * The outer type argument is itself a {@code List<ByteBuf>} rather than a {@code Class}, so a
         * filter that only accepts {@link Class} type arguments never looks far enough.
         */
        List<List<ByteBuf>> handsBackNestedListsOfBuffers();

        void writesIntoThePacketBufferAsItShould(PacketBuffer buffer);

        interface ANestedSmuggler {

            ByteBuf leak();
        }
    }

    private interface AnExampleListener extends PacketListener {

        void onExample(@NotNull AnExamplePacket packet);
    }

    private record AnExamplePacket(int value) implements Packet<AnExampleListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            buffer.writeVarInt(this.value);
        }

        @Override
        public void handle(final @NotNull AnExampleListener listener) {
            listener.onExample(this);
        }
    }

    private static final class RecordingListener implements AnExampleListener {

        private AnExamplePacket received;

        @Override
        public void onExample(final @NotNull AnExamplePacket packet) {
            this.received = packet;
        }
    }
}
