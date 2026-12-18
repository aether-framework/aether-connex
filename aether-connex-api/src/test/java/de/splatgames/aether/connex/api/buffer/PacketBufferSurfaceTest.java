package de.splatgames.aether.connex.api.buffer;

import io.netty.buffer.ByteBuf;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The buffer offers no read that could allocate without being told how much it may allocate.
 *
 * <p>Checked by reflection rather than by reading the class, because the rule is about a method that
 * does not exist. The classification below is a table rather than a rule over method names: a
 * heuristic passes the moment somebody names a method the way it did not expect, which is exactly
 * when it was supposed to fire. Every public method is named here, so adding one without saying how
 * it is bounded fails this class before it can reach a wire.
 */
class PacketBufferSurfaceTest {

    /**
     * How a method is kept from reading an unbounded amount.
     */
    private enum Bound {

        /**
         * The read consumes a number of bytes its own grammar fixes: a fixed-width value, a
         * variable-length integer capped at three or ten bytes, or an enum bounded by the constants
         * its type declares. A caller-supplied maximum would add nothing.
         */
        ITS_OWN_GRAMMAR,

        /**
         * The read consumes a length the peer declared, so the only thing that bounds it is the
         * maximum the caller passes in. Such a method must take that maximum, and no overload of it
         * may exist without one.
         */
        A_CALLER_SUPPLIED_MAXIMUM,

        /**
         * The method reads nothing off the wire: a factory, a write, or a question about the state
         * of the buffer.
         */
        NOTHING
    }

    private static final Map<String, Bound> CLASSIFICATION = classification();

    private static final List<String> PUBLIC_FIELDS = List.of("VAR_INT_INCOMPLETE");

    private static Map<String, Bound> classification() {
        final Map<String, Bound> table = new LinkedHashMap<>();
        table.put("wrapping(ByteBuf)", Bound.NOTHING);
        table.put("readableBytes()", Bound.NOTHING);

        table.put("readBoolean()", Bound.ITS_OWN_GRAMMAR);
        table.put("readByte()", Bound.ITS_OWN_GRAMMAR);
        table.put("readShort()", Bound.ITS_OWN_GRAMMAR);
        table.put("readInt()", Bound.ITS_OWN_GRAMMAR);
        table.put("readLong()", Bound.ITS_OWN_GRAMMAR);
        table.put("readFloat()", Bound.ITS_OWN_GRAMMAR);
        table.put("readDouble()", Bound.ITS_OWN_GRAMMAR);
        table.put("readVarInt()", Bound.ITS_OWN_GRAMMAR);
        table.put("readVarIntIfComplete()", Bound.ITS_OWN_GRAMMAR);
        table.put("readVarIntZigZag()", Bound.ITS_OWN_GRAMMAR);
        table.put("readVarLong()", Bound.ITS_OWN_GRAMMAR);
        table.put("readVarLongZigZag()", Bound.ITS_OWN_GRAMMAR);
        table.put("readEnum(Class)", Bound.ITS_OWN_GRAMMAR);

        table.put("readString(int)", Bound.A_CALLER_SUPPLIED_MAXIMUM);
        table.put("readByteArray(int)", Bound.A_CALLER_SUPPLIED_MAXIMUM);

        table.put("writeBoolean(boolean)", Bound.NOTHING);
        table.put("writeByte(byte)", Bound.NOTHING);
        table.put("writeShort(short)", Bound.NOTHING);
        table.put("writeInt(int)", Bound.NOTHING);
        table.put("writeLong(long)", Bound.NOTHING);
        table.put("writeFloat(float)", Bound.NOTHING);
        table.put("writeDouble(double)", Bound.NOTHING);
        table.put("writeVarInt(int)", Bound.NOTHING);
        table.put("writeVarIntZigZag(int)", Bound.NOTHING);
        table.put("writeVarLong(long)", Bound.NOTHING);
        table.put("writeVarLongZigZag(long)", Bound.NOTHING);
        table.put("writeString(String)", Bound.NOTHING);
        table.put("writeByteArray(byte[])", Bound.NOTHING);
        table.put("writeEnum(Enum)", Bound.NOTHING);
        return Map.copyOf(table);
    }

    @Test
    void everyPublicMethodSaysHowItIsBoundedSoANewOneCannotArriveUnclassified() {
        assertThat(publicSignatures())
                .containsExactlyInAnyOrderElementsOf(CLASSIFICATION.keySet());
    }

    @Test
    void everyReadBoundedOnlyByACallerSuppliedMaximumTakesThatMaximumAsItsLastParameter() {
        final List<String> withoutAMaximum = new ArrayList<>();
        for (final Method method : publicMethods()) {
            if (CLASSIFICATION.get(signatureOf(method)) != Bound.A_CALLER_SUPPLIED_MAXIMUM) {
                continue;
            }
            final Class<?>[] parameters = method.getParameterTypes();
            if (parameters.length == 0 || parameters[parameters.length - 1] != int.class) {
                withoutAMaximum.add(signatureOf(method));
            }
        }

        assertThat(withoutAMaximum).isEmpty();
    }

    @Test
    void noReadThatNeedsAMaximumHasAnOverloadWithoutOne() {
        final List<String> boundedNames = publicMethods().stream()
                .filter(method -> CLASSIFICATION.get(signatureOf(method))
                        == Bound.A_CALLER_SUPPLIED_MAXIMUM)
                .map(Method::getName)
                .distinct()
                .toList();
        assertThat(boundedNames).isNotEmpty();

        final List<String> overloadsWithoutAMaximum = publicMethods().stream()
                .filter(method -> boundedNames.contains(method.getName()))
                .filter(method -> CLASSIFICATION.get(signatureOf(method))
                        != Bound.A_CALLER_SUPPLIED_MAXIMUM)
                .map(PacketBufferSurfaceTest::signatureOf)
                .toList();

        assertThat(overloadsWithoutAMaximum).isEmpty();
    }

    @Test
    void theBufferHandsBackNoRouteToTheByteBufItWrapsThatWouldSkipTheLimits() {
        final List<String> leaks = publicMethods().stream()
                .filter(PacketBufferSurfaceTest::returnsOrHandsOffAByteBuf)
                .map(PacketBufferSurfaceTest::signatureOf)
                .toList();

        assertThat(leaks).isEmpty();
    }

    @Test
    void theByteBufEscapeCheckActuallyFlagsEveryShapeItIsMeantToCatch() {
        // Without this, the assertion above that no leak exists would pass just as well against a
        // check that flags nothing at all - the same gap the copy counter in PacketBufferTest closes
        // for the allocation-ordering tests, applied here to the reflective check instead.
        final List<String> flagged = Arrays.stream(LeakyFixture.class.getDeclaredMethods())
                .filter(PacketBufferSurfaceTest::returnsOrHandsOffAByteBuf)
                .map(Method::getName)
                .toList();

        assertThat(flagged).containsExactlyInAnyOrder(
                "leaksTheBufferDirectly", "leaksAnArrayOfBuffers", "leaksAListOfBuffers",
                "leaksByWritingIntoACallerSuppliedBuffer");
    }

    @Test
    void theClassificationItselfNamesAtLeastOneReadOfEachKindSoTheTableCannotBeVacuous() {
        assertThat(CLASSIFICATION.values()).contains(Bound.ITS_OWN_GRAMMAR,
                Bound.A_CALLER_SUPPLIED_MAXIMUM, Bound.NOTHING);
    }

    @Test
    void theDeclaringClassFilterCannotHideAnInheritedMethodBecausePacketBufferHasNoSupertype() {
        // publicMethods() below drops every method whose getDeclaringClass() is not PacketBuffer
        // itself, which is only sound while PacketBuffer extends nothing but Object and implements no
        // interface - the moment either changes, an unbounded read declared on the supertype or
        // interface would be silently dropped before the classification table is ever consulted.
        assertThat(PacketBuffer.class.getSuperclass()).isEqualTo(Object.class);
        assertThat(PacketBuffer.class.getInterfaces()).isEmpty();
    }

    @Test
    void everyPublicFieldIsNamedSoANewOneCannotArriveUnnoticed() {
        assertThat(publicFieldNames()).containsExactlyInAnyOrderElementsOf(PUBLIC_FIELDS);
    }

    @Test
    void noPublicFieldCouldHandOutTheWrappedBufferOrAnythingThatReachesIt() {
        // getMethods() alone cannot see a public field, so a public final ByteBuf field would hand
        // out the wrapped buffer with every test above still green. getFields() sees the whole
        // hierarchy, including Object's, and a static final primitive is a value rather than a route:
        // it is the only shape allowed through, which is what makes an empty result here a guarantee.
        final List<String> routesBackOut = Arrays.stream(PacketBuffer.class.getFields())
                .filter(field -> !field.getType().isPrimitive()
                        || !Modifier.isStatic(field.getModifiers())
                        || !Modifier.isFinal(field.getModifiers()))
                .map(Field::getName)
                .toList();

        assertThat(routesBackOut).isEmpty();
    }

    @Test
    void thePublicFieldCheckActuallyFlagsAFieldThatWouldHandTheBufferOut() {
        final List<String> flagged = Arrays.stream(LeakyFixture.class.getFields())
                .filter(field -> !field.getType().isPrimitive()
                        || !Modifier.isStatic(field.getModifiers())
                        || !Modifier.isFinal(field.getModifiers()))
                .map(Field::getName)
                .toList();

        assertThat(flagged).containsExactlyInAnyOrder("LEAKED_BUFFER", "mutableCount", "instanceCount");
    }

    private static List<String> publicFieldNames() {
        return Arrays.stream(PacketBuffer.class.getFields())
                .map(Field::getName)
                .toList();
    }

    private static List<Method> publicMethods() {
        return Arrays.stream(PacketBuffer.class.getMethods())
                .filter(method -> method.getDeclaringClass() == PacketBuffer.class)
                .filter(method -> !method.isSynthetic())
                .toList();
    }

    /**
     * Every shape by which a caller could reach the raw buffer without going through a bounded read.
     * {@link PacketBuffer#wrapping(ByteBuf)} is the one legitimate exception: it is how a view is
     * built, not a route back out of one.
     */
    private static boolean returnsOrHandsOffAByteBuf(final Method method) {
        final Class<?> returnType = method.getReturnType();
        if (ByteBuf.class.isAssignableFrom(returnType)) {
            return true;
        }
        if (returnType.isArray() && ByteBuf.class.isAssignableFrom(returnType.getComponentType())) {
            return true;
        }
        if (genericTypeArgumentIsAByteBuf(method.getGenericReturnType())) {
            return true;
        }
        if ("wrapping".equals(method.getName())) {
            return false;
        }
        for (final Class<?> parameter : method.getParameterTypes()) {
            if (ByteBuf.class.isAssignableFrom(parameter)) {
                return true;
            }
        }
        return false;
    }

    private static boolean genericTypeArgumentIsAByteBuf(final Type type) {
        if (!(type instanceof ParameterizedType parameterized)) {
            return false;
        }
        for (final Type argument : parameterized.getActualTypeArguments()) {
            if (argument instanceof Class<?> argumentType && ByteBuf.class.isAssignableFrom(argumentType)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Exists only so {@link #theByteBufEscapeCheckActuallyFlagsEveryShapeItIsMeantToCatch()} has
     * something to flag. An assertion that a check finds nothing proves nothing about whether the
     * check can fire at all unless something is shown to trip it.
     */
    @SuppressWarnings("unused")
    private static final class LeakyFixture {

        public static final ByteBuf LEAKED_BUFFER = null;

        public static int mutableCount = 0;

        // Non-static, so it is the one member of this fixture the !isStatic() clause of the rule
        // below can actually decide the outcome for; without it, deleting that clause from the rule
        // leaves this whole test class green.
        public final int instanceCount = 0;

        public ByteBuf leaksTheBufferDirectly() {
            return null;
        }

        public ByteBuf[] leaksAnArrayOfBuffers() {
            return null;
        }

        public List<ByteBuf> leaksAListOfBuffers() {
            return null;
        }

        public void leaksByWritingIntoACallerSuppliedBuffer(final ByteBuf destination) {
            // Never called; only its signature is inspected.
        }
    }

    private static List<String> publicSignatures() {
        return publicMethods().stream()
                .map(PacketBufferSurfaceTest::signatureOf)
                .toList();
    }

    /**
     * Simple names, so that the table above reads the way the source does.
     */
    private static String signatureOf(final Method method) {
        return Arrays.stream(method.getParameterTypes())
                .map(Class::getSimpleName)
                .collect(Collectors.joining(", ", method.getName() + "(", ")"));
    }
}
