package de.splatgames.aether.connex.api.protocol;

import io.netty.buffer.ByteBuf;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Proxy;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.nio.channels.SocketChannel;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The set of policy cases is closed against a fourth, and nothing a custom callback can reach hands
 * out a buffer, a channel or a handler context.
 *
 * <p>The second claim is made over the published surface rather than by reading the file: a context
 * that grew an accessor returning a buffer would satisfy every signature-level check while handing a
 * user exactly what this framework refuses to hand out. So the check walks the types reachable
 * through public methods, public constructors and public fields, transitively, decomposing generic
 * type arguments on the way, and reports the path it took to anything forbidden.
 *
 * <p>"Forbidden" is decided by capability first and by name only as a backstop:
 * {@link java.nio.channels.SocketChannel} is caught because it is a
 * {@link java.nio.channels.Channel}, not because its name is on a list. The walk stops descending at
 * types outside {@code de.splatgames.aether.connex} - a JDK type cannot grow a Netty accessor - but
 * checks each one before it stops, which is what catches a {@code ByteBuf} named directly.
 *
 * <p>Every fixture below reproduces one shape the walk must actually find, because a reflective check
 * that has only ever been run against a compliant tree is a check nobody has seen fail. A new branch
 * in {@link #rawTypesOf(java.util.List, java.util.Set)} needs a fixture and a test of its own.
 */
class UnexpectedPacketPolicySurfaceTest {

    /**
     * The backstop for a shape {@link #FORBIDDEN_SUPERTYPES} does not reach - a re-declaration of the
     * same shape somewhere neither the package prefixes nor those interfaces see.
     */
    private static final Set<String> FORBIDDEN_SIMPLE_NAMES = Set.of(
            "ByteBuf", "ByteBufHolder", "ByteBuffer", "Channel", "ChannelHandlerContext",
            "ChannelPipeline", "PacketBuffer");

    /**
     * What makes a type forbidden by capability rather than by name, so a differently named subtype
     * cannot slip past.
     */
    private static final List<Class<?>> FORBIDDEN_SUPERTYPES = List.of(
            java.nio.Buffer.class,
            java.nio.channels.Channel.class,
            java.io.InputStream.class,
            java.io.OutputStream.class,
            io.netty.util.ReferenceCounted.class);

    private static final String OWN_PREFIX = "de.splatgames.aether.connex.";

    @Test
    void theThreeCasesAreClosedAgainstAFourthFromOutside() {
        assertThat(UnexpectedPacketPolicy.class.isSealed())
                .as("a fourth answer to an unexpected packet must not be addable from outside")
                .isTrue();
        assertThat(permittedCases())
                .containsExactlyInAnyOrder(
                        UnexpectedPacketPolicy.Close.class,
                        UnexpectedPacketPolicy.Drop.class,
                        UnexpectedPacketPolicy.Custom.class);
    }

    @Test
    void noPermittedCaseCanBeSubclassedToBecomeAFourth() {
        for (final Class<?> permitted : permittedCases()) {
            assertThat(Modifier.isFinal(permitted.getModifiers()))
                    .as("%s must be final, or a subclass of it is the fourth case", permitted.getName())
                    .isTrue();
        }
    }

    @Test
    void aFourthCaseCannotBeConjuredByADynamicProxyEither() {
        assertThatThrownBy(() -> Proxy.newProxyInstance(
                UnexpectedPacketPolicy.class.getClassLoader(),
                new Class<?>[]{UnexpectedPacketPolicy.class},
                (proxy, method, arguments) -> null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("sealed interface");
    }

    @Test
    void aCustomCallbackIsHandedOnePacketContextAndNothingElse() {
        final List<Method> abstractMethods = Arrays.stream(UnexpectedPacketPolicy.Callback.class.getMethods())
                .filter(method -> Modifier.isAbstract(method.getModifiers()))
                .toList();

        assertThat(abstractMethods).hasSize(1);
        final Method callbackMethod = abstractMethods.getFirst();
        assertThat(callbackMethod.getName()).isEqualTo("onUnexpectedPacket");
        assertThat(callbackMethod.getReturnType()).isEqualTo(void.class);
        assertThat(callbackMethod.getParameterTypes()).containsExactly(PacketContext.class);
    }

    @Test
    void nothingACustomCallbackCanReachExposesABufferAChannelOrAHandlerContext() {
        final SurfaceWalk walk = walk(UnexpectedPacketPolicy.Callback.class);

        assertThat(walk.visited())
                .as("the walk must actually have traversed the callback's parameter and its own "
                        + "accessors, or an empty result proves nothing")
                .contains(PacketContext.class, PhaseId.class, PacketDirection.class);
        assertThat(walk.forbidden())
                .as("a custom callback is handed a packet context and nothing that leads to a "
                        + "buffer, a channel or a handler context")
                .isEmpty();
    }

    @Test
    void nothingOnThePolicysOwnSurfaceExposesABufferAChannelOrAHandlerContext() {
        final List<Class<?>> roots = new ArrayList<>();
        roots.add(UnexpectedPacketPolicy.class);
        roots.add(UnexpectedPacketPolicy.Callback.class);
        roots.addAll(permittedCases());

        final SurfaceWalk walk = walk(roots.toArray(new Class<?>[0]));

        assertThat(walk.visited())
                .contains(PacketContext.class, PhaseId.class, PacketDirection.class,
                        UnexpectedPacketPolicy.Callback.class);
        assertThat(walk.forbidden())
                .as("no case of the policy, and nothing reachable from one, hands out a buffer, a "
                        + "channel or a handler context")
                .isEmpty();
    }

    @Test
    void theWalkFindsALeakThreeTypesBelowTheCallback() {
        final SurfaceWalk walk = walk(LeakyCallbackFixture.class);

        assertThat(walk.forbidden())
                .as("the walk must follow accessors transitively, not only look at the callback's "
                        + "own parameter")
                .hasSize(1);
        assertThat(walk.forbidden().getFirst())
                .contains("LeakyCallbackFixture")
                .contains("LeakyContextFixture")
                .contains("LeakyHolderFixture")
                .contains("io.netty.buffer.ByteBuf");
    }

    @Test
    void theWalkFindsALeakHiddenInAGenericTypeArgument() {
        final SurfaceWalk walk = walk(GenericLeakCallbackFixture.class);

        assertThat(walk.forbidden())
                .as("a buffer reached only as a type argument is erased out of the raw type and "
                        + "would otherwise pass unseen")
                .hasSize(1);
        assertThat(walk.forbidden().getFirst()).contains("io.netty.buffer.ByteBuf");
    }

    @Test
    void theWalkCatchesAJdkChannelSubtypeTheNameListDoesNotMention() {
        final SurfaceWalk walk = walk(SocketChannelAccessorFixture.class);

        assertThat(walk.forbidden())
                .as("java.nio.channels.SocketChannel is a java.nio.channels.Channel and must be "
                        + "caught by capability, not only by a name nobody added to the list")
                .hasSize(1);
        assertThat(walk.forbidden().getFirst()).contains("SocketChannelAccessorFixture", "channel()");
    }

    @Test
    void theWalkCatchesAnOutputStreamAccessor() {
        final SurfaceWalk walk = walk(OutputStreamAccessorFixture.class);

        assertThat(walk.forbidden())
                .as("an OutputStream hands a callback a raw sink exactly as a ByteBuf would")
                .hasSize(1);
        assertThat(walk.forbidden().getFirst()).contains("OutputStreamAccessorFixture", "sink()");
    }

    @Test
    void theWalkCatchesAByteArrayShapedPayloadAccessor() {
        final SurfaceWalk walk = walk(BytePayloadAccessorFixture.class);

        assertThat(walk.forbidden())
                .as("a byte[] accessor is the unbounded read this framework refuses to hand a "
                        + "callback, and reducing the array to its (dropped) primitive component "
                        + "must not make it invisible")
                .hasSize(1);
        assertThat(walk.forbidden().getFirst()).contains("BytePayloadAccessorFixture", "payload()");
    }

    @Test
    void theWalkFollowsADeclaredExceptionTypeToTheBufferItCarries() {
        final SurfaceWalk walk = walk(ThrowingCallbackFixture.class);

        assertThat(walk.visited())
                .as("the walk must actually have reached the declared exception type, or an empty "
                        + "forbidden list proves nothing")
                .contains(LeakyFailure.class);
        // Throwable's own inherited surface adds a second, genuine finding here -
        // printStackTrace(PrintStream) takes a java.io.OutputStream subtype - so this asserts the
        // buffer path is present among the findings rather than asserting an exact count.
        assertThat(walk.forbidden())
                .as("a buffer reachable only through a caught exception is exactly as reachable as "
                        + "one returned directly")
                .anySatisfy(path -> assertThat(path)
                        .contains("ThrowingCallbackFixture", "LeakyFailure", "buffer()", "io.netty.buffer.ByteBuf"));
    }

    @Test
    void theWalkFollowsAPublicFieldOfAForbiddenType() {
        final SurfaceWalk walk = walk(PublicFieldLeakFixture.class);

        assertThat(walk.forbidden())
                .as("a public field is as reachable to a caller as a public accessor method")
                .hasSize(1);
        assertThat(walk.forbidden().getFirst()).contains("PublicFieldLeakFixture", "buffer", "io.netty.buffer.ByteBuf");
    }

    @Test
    void theWalkFollowsAPublicConstructorParameter() {
        final SurfaceWalk walk = walk(PublicConstructorLeakFixture.class);

        assertThat(walk.forbidden())
                .as("a public constructor parameter is as much a public surface as a method's")
                .hasSize(1);
        assertThat(walk.forbidden().getFirst())
                .contains("PublicConstructorLeakFixture", "<init>()", "io.netty.buffer.ByteBuf");
    }

    @Test
    void theWalkCatchesAnArrayOfAForbiddenTypeAsItsOwnComponent() {
        final SurfaceWalk walk = walk(ArrayComponentLeakFixture.class);

        assertThat(walk.forbidden())
                .as("Class#isArray branch: an array's component type is a forbidden type reduced "
                        + "the ordinary way")
                .hasSize(1);
        assertThat(walk.forbidden().getFirst()).contains("io.netty.buffer.ByteBuf");
    }

    @Test
    void theWalkCatchesAGenericArrayTypesComponentBound() {
        final SurfaceWalk walk = walk(GenericArrayLeakFixture.class);

        assertThat(walk.forbidden())
                .as("GenericArrayType branch: T[] where T extends ByteBuf")
                .hasSize(1);
        assertThat(walk.forbidden().getFirst()).contains("io.netty.buffer.ByteBuf");
    }

    @Test
    void theWalkCatchesAWildcardsUpperBound() {
        final SurfaceWalk walk = walk(WildcardLeakFixture.class);

        assertThat(walk.forbidden())
                .as("WildcardType branch: List<? extends ByteBuf>")
                .hasSize(1);
        assertThat(walk.forbidden().getFirst()).contains("io.netty.buffer.ByteBuf");
    }

    @Test
    void theWalkCatchesATypeVariablesBound() {
        final SurfaceWalk walk = walk(TypeVariableLeakFixture.class);

        assertThat(walk.forbidden())
                .as("TypeVariable branch: <T extends ByteBuf> T get()")
                .hasSize(1);
        assertThat(walk.forbidden().getFirst()).contains("io.netty.buffer.ByteBuf");
    }

    /**
     * Leaks a buffer three types below its own parameter, so the walk has to follow accessors rather
     * than inspect one signature.
     */
    interface LeakyCallbackFixture {

        void onUnexpectedPacket(LeakyContextFixture context);
    }

    interface LeakyContextFixture {

        LeakyHolderFixture holder();
    }

    interface LeakyHolderFixture {

        ByteBuf buffer();
    }

    interface GenericLeakCallbackFixture {

        void onUnexpectedPacket(GenericLeakContextFixture context);
    }

    interface GenericLeakContextFixture {

        List<ByteBuf> buffers();
    }

    interface SocketChannelAccessorFixture {

        SocketChannel channel();
    }

    interface OutputStreamAccessorFixture {

        OutputStream sink();
    }

    /**
     * The unbounded read this framework does not have, spelled as a primitive array: the one shape
     * whose component {@link #rawTypesOf(java.util.List, java.util.Set)} would otherwise drop.
     */
    interface BytePayloadAccessorFixture {

        byte[] payload();
    }

    /**
     * Reached only through a declared exception type, which a callback catches and can then read
     * accessors off exactly as it reads a return value.
     */
    static class LeakyFailure extends Exception {

        private final ByteBuf buffer;

        LeakyFailure(final ByteBuf buffer) {
            this.buffer = buffer;
        }

        public ByteBuf buffer() {
            return this.buffer;
        }
    }

    interface ThrowingCallbackFixture {

        void onUnexpectedPacket(PacketContext context) throws LeakyFailure;
    }

    static class PublicFieldLeakFixture {

        public ByteBuf buffer;
    }

    static class PublicConstructorLeakFixture {

        public PublicConstructorLeakFixture(final ByteBuf buffer) {
            // Nothing to assign; the fixture exists for its constructor's declared parameter type.
        }
    }

    interface ArrayComponentLeakFixture {

        ByteBuf[] buffers();
    }

    interface GenericArrayLeakFixture {

        <T extends ByteBuf> T[] items();
    }

    interface WildcardLeakFixture {

        List<? extends ByteBuf> values();
    }

    interface TypeVariableLeakFixture {

        <T extends ByteBuf> T get();
    }

    /**
     * {@link Class#getPermittedSubclasses()} answers {@code null} for a class that is not sealed, so
     * the assertion below is what turns "stopped being sealed" into the finding it is rather than a
     * stray exception.
     */
    private static List<Class<?>> permittedCases() {
        final Class<?>[] permitted = UnexpectedPacketPolicy.class.getPermittedSubclasses();

        assertThat(permitted)
                .as("UnexpectedPacketPolicy must be sealed, or its cases are not a closed set at all")
                .isNotNull();
        return List.of(permitted);
    }

    private record SurfaceWalk(Set<Class<?>> visited, List<String> forbidden) {
    }

    /**
     * Descends into a type only while it belongs to this framework: a JDK type cannot grow a Netty
     * accessor, and expanding one would pull in most of the platform for nothing. Every type reached
     * is checked before that decision is made.
     */
    private static SurfaceWalk walk(final Class<?>... roots) {
        final Set<Class<?>> visited = new LinkedHashSet<>();
        final Map<Class<?>, String> pathTo = new LinkedHashMap<>();
        final List<String> forbidden = new ArrayList<>();
        final Deque<Class<?>> pending = new ArrayDeque<>();

        for (final Class<?> root : roots) {
            if (visited.add(root)) {
                pathTo.put(root, root.getSimpleName());
                pending.add(root);
            }
        }

        while (!pending.isEmpty()) {
            final Class<?> current = pending.removeFirst();
            for (final SurfaceMember member : membersOf(current)) {
                for (final Class<?> reached : rawTypesOf(member.types(), new HashSet<>())) {
                    if (!visited.add(reached)) {
                        continue;
                    }
                    final String path = pathTo.get(current) + " -> " + member.name() + " -> " + reached.getName();
                    pathTo.put(reached, path);
                    if (isForbidden(reached)) {
                        forbidden.add(path);
                    } else if (reached.getName().startsWith(OWN_PREFIX)) {
                        pending.add(reached);
                    }
                }
            }
        }
        return new SurfaceWalk(visited, forbidden);
    }

    /**
     * Declared exception types are part of the surface: a callback that catches one reaches its
     * accessors exactly as it reaches a return value.
     */
    private static List<SurfaceMember> membersOf(final Class<?> owner) {
        final List<SurfaceMember> members = new ArrayList<>();
        for (final Method method : owner.getMethods()) {
            final List<Type> types = new ArrayList<>();
            types.add(method.getGenericReturnType());
            types.addAll(List.of(method.getGenericParameterTypes()));
            types.addAll(List.of(method.getGenericExceptionTypes()));
            members.add(new SurfaceMember(method.getName() + "()", types));
        }
        for (final Constructor<?> constructor : owner.getConstructors()) {
            final List<Type> types = new ArrayList<>();
            types.addAll(List.of(constructor.getGenericParameterTypes()));
            types.addAll(List.of(constructor.getGenericExceptionTypes()));
            members.add(new SurfaceMember("<init>()", types));
        }
        for (final Field field : owner.getFields()) {
            members.add(new SurfaceMember(field.getName(), List.of(field.getGenericType())));
        }
        return members;
    }

    /**
     * Reduces a generic type to the classes it can carry. A {@code byte[]} is kept as itself rather
     * than reduced to its component, which is primitive and would be dropped - hiding the one shape
     * this walk catches by name. The {@code seen} set stops a type variable bounded by itself.
     */
    private static Set<Class<?>> rawTypesOf(final List<Type> types, final Set<Type> seen) {
        final Set<Class<?>> raw = new LinkedHashSet<>();
        for (final Type type : types) {
            if (!seen.add(type)) {
                continue;
            }
            switch (type) {
                case Class<?> clazz when clazz.isArray() && clazz.getComponentType() == byte.class ->
                        raw.add(clazz);
                case Class<?> clazz when clazz.isArray() ->
                        raw.addAll(rawTypesOf(List.of(clazz.getComponentType()), seen));
                case Class<?> clazz -> {
                    if (!clazz.isPrimitive()) {
                        raw.add(clazz);
                    }
                }
                case ParameterizedType parameterized -> {
                    final List<Type> parts = new ArrayList<>();
                    parts.add(parameterized.getRawType());
                    parts.addAll(List.of(parameterized.getActualTypeArguments()));
                    raw.addAll(rawTypesOf(parts, seen));
                }
                case GenericArrayType array ->
                        raw.addAll(rawTypesOf(List.of(array.getGenericComponentType()), seen));
                case WildcardType wildcard -> {
                    final List<Type> bounds = new ArrayList<>(List.of(wildcard.getUpperBounds()));
                    bounds.addAll(List.of(wildcard.getLowerBounds()));
                    raw.addAll(rawTypesOf(bounds, seen));
                }
                case TypeVariable<?> variable ->
                        raw.addAll(rawTypesOf(List.of(variable.getBounds()), seen));
                default -> {
                    // No other Type implementation exists in the JDK's reflective model.
                }
            }
        }
        return raw;
    }

    /**
     * Capability first - a subtype of any of {@link #FORBIDDEN_SUPERTYPES} - and the package prefixes
     * and name list only as a backstop for a shape those interfaces do not reach.
     */
    private static boolean isForbidden(final Class<?> type) {
        final String name = type.getName();
        if (name.startsWith("io.netty.")
                || name.startsWith("de.splatgames.aether.connex.api.buffer.")
                || FORBIDDEN_SIMPLE_NAMES.contains(type.getSimpleName())) {
            return true;
        }
        if (type.isArray() && type.getComponentType() == byte.class) {
            return true;
        }
        for (final Class<?> forbiddenSupertype : FORBIDDEN_SUPERTYPES) {
            if (forbiddenSupertype.isAssignableFrom(type)) {
                return true;
            }
        }
        return false;
    }

    private record SurfaceMember(String name, List<Type> types) {
    }
}
