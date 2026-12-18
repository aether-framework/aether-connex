package de.splatgames.aether.connex.api.connection;

import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.net.SocketAddress;
import java.nio.channels.SocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.function.Supplier;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class ConnectionSurfaceTest {

    private static final String OWN_PREFIX = "de.splatgames.aether.connex.";

    private static final String ALLOWED_NETTY_PREFIX = "io.netty.buffer.";

    // The engine capabilities the walk still refuses even inside a package it otherwise allows:
    // java.util.concurrent.ExecutorService sits squarely under "java.util." and would slip past a
    // plain package allowlist, which is exactly why the two checks are combined rather than either
    // one standing alone.
    private static final List<Class<?>> ENGINE_SUPERTYPES = List.of(
            java.nio.channels.Channel.class,
            java.util.concurrent.Executor.class,
            ExecutorService.class);

    // The module's legal vocabulary is small enough to name positively rather than trying to name
    // every engine type a signature could smuggle in by simple name: java.net.Socket and
    // java.nio.channels.Selector are each one hop from a channel and neither used to be on any name
    // list this walk kept, which is exactly how they would have escaped it. A type outside these
    // packages is forbidden regardless of what it is called; a type inside one of them is still
    // forbidden if it is assignable to an engine supertype above.
    private static final Set<String> ALLOWED_PACKAGE_PREFIXES = Set.of(
            "java.lang.", "java.util.", ALLOWED_NETTY_PREFIX, OWN_PREFIX);

    // A handful of JDK types are allowed by exact name rather than by opening their whole package:
    // java.io.Serializable is a marker interface with no accessor of its own, reached only once the
    // walk follows a class's own declared supertypes rather than only its methods, and
    // java.net.SocketAddress is the value Connection.remoteAddress() returns - a value, not a
    // channel, and nothing reachable from it names an engine type. Allowing all of java.io or all of
    // java.net would let java.io.InputStream or java.net.Socket through the same door.
    private static final Set<String> ALLOWED_EXACT_TYPES = Set.of(
            "java.io.Serializable",
            "java.net.SocketAddress");

    @Test
    void nothingReachableFromWhatAUserHoldsNamesAChannelAnEventLoopOrAHandlerContext() throws IOException {
        final SurfaceWalk walk = walk(apiConnectionRoots());

        assertThat(walk.visited())
                .as("the walk must have followed the connection's own signatures, or an empty "
                        + "finding list proves nothing")
                .contains(Packet.class, PhaseId.class, ConnectionAttributes.class,
                        Connection.CloseListener.class);
        assertThat(walk.forbidden())
                .as("no member of what a user holds, and nothing reachable through one, leads to a "
                        + "channel, an event loop or a handler context")
                .isEmpty();
    }

    @Test
    void theWalkFindsAnEngineTypeReturnedThreeTypesBelowTheConnection() {
        final SurfaceWalk walk = walk(LeakyConnectionFixture.class);

        assertThat(walk.forbidden())
                .as("the walk must follow accessors transitively rather than read one signature")
                .hasSize(1);
        assertThat(walk.forbidden().getFirst())
                .contains("LeakyConnectionFixture", "LeakyAttributesFixture", "LeakyHolderFixture",
                        "java.util.concurrent.ExecutorService");
    }

    @Test
    void theWalkFindsAnEngineTypeHiddenInAGenericTypeArgument() {
        final SurfaceWalk walk = walk(GenericLeakFixture.class);

        assertThat(walk.forbidden())
                .as("an executor reached only as a type argument is erased out of the raw type and "
                        + "would otherwise pass unseen")
                .hasSize(1);
        assertThat(walk.forbidden().getFirst()).contains("java.util.concurrent.ExecutorService");
    }

    @Test
    void theWalkCatchesAJdkChannelSubtypeNoNameListMentions() {
        final SurfaceWalk walk = walk(SocketChannelFixture.class);

        assertThat(walk.forbidden())
                .as("java.nio.channels.SocketChannel is a java.nio.channels.Channel and must be "
                        + "caught by capability, and by living outside the module's allowed "
                        + "packages, rather than by a name somebody remembered to list")
                .hasSize(1);
        assertThat(walk.forbidden().getFirst()).contains("SocketChannelFixture", "channel()");
    }

    @Test
    void theWalkTreatsAPublicFieldAsReachableAsAnAccessor() {
        final SurfaceWalk walk = walk(PublicFieldLeakFixture.class);

        assertThat(walk.forbidden()).hasSize(1);
        assertThat(walk.forbidden().getFirst())
                .contains("PublicFieldLeakFixture", "executor", "java.util.concurrent.ExecutorService");
    }

    @Test
    void theWalkFindsAnEngineTypeReturnedByAProtectedAccessor() {
        final SurfaceWalk walk = walk(ProtectedAccessorLeakFixture.class);

        assertThat(walk.forbidden())
                .as("Class.getMethods() only sees public members; a protected accessor is exactly "
                        + "as reachable to a subclass overriding it and the walk must not stop at "
                        + "public")
                .hasSize(1);
        assertThat(walk.forbidden().getFirst())
                .contains("ProtectedAccessorLeakFixture", "engine()", "java.util.concurrent.ExecutorService");
    }

    @Test
    void theWalkFindsAnEngineTypeNamedOnlyInAGenericSupertype() {
        final SurfaceWalk walk = walk(GenericSupertypeLeakFixture.class);

        assertThat(walk.forbidden())
                .as("no bridge method exists for Supplier<ExecutorService>.get() on an interface "
                        + "that never overrides it, and the inherited method's own generic return "
                        + "type is the erased type variable, not the type argument - only reading "
                        + "the generic interface itself recovers it")
                .hasSize(1);
        assertThat(walk.forbidden().getFirst()).contains("java.util.concurrent.ExecutorService");
    }

    @Test
    void theBufferIsTheOneNettyTypeTheWalkLetsThrough() {
        final SurfaceWalk walk = walk(BufferHoldingFixture.class);

        assertThat(walk.visited())
                .as("the walk must have reached the buffer to have had the chance to reject it")
                .contains(io.netty.buffer.ByteBuf.class);
        assertThat(walk.forbidden())
                .as("a packet writes itself into a buffer, so a buffer is reachable from a "
                        + "connection by design and is not what this walk is looking for")
                .isEmpty();
    }

    @Test
    void theSurfaceAUserHoldsIsSendCloseEnterPhasePhaseAttributesRemoteAddressAndACloseListener() {
        final List<String> methods = Arrays.stream(Connection.class.getMethods())
                .filter(method -> Modifier.isAbstract(method.getModifiers()))
                .map(Method::getName)
                .sorted()
                .toList();

        assertThat(methods)
                .as("a method added here is a promise to every implementation, including the test "
                        + "doubles users write")
                .containsExactly("attributes", "close", "enterPhase", "onClose", "phase",
                        "remoteAddress", "send");
    }

    @Test
    void enterPhaseTakesAPhaseAndReturnsNothing() throws NoSuchMethodException {
        final Method enterPhase = Connection.class.getMethod("enterPhase", PhaseId.class);

        assertThat(enterPhase.getReturnType())
                .as("a phase change is asked for and takes effect, so there is no result to hand "
                        + "back and nothing for a caller to wait on")
                .isEqualTo(void.class);
    }

    @Test
    void sendTakesAPacketAndCloseTakesNothing() throws NoSuchMethodException {
        assertThat(Connection.class.getMethod("send", Packet.class).getReturnType()).isEqualTo(void.class);
        assertThat(Connection.class.getMethod("close").getReturnType()).isEqualTo(void.class);
        assertThat(Connection.class.getMethod("phase").getReturnType()).isEqualTo(PhaseId.class);
        assertThat(Connection.class.getMethod("attributes").getReturnType())
                .isEqualTo(ConnectionAttributes.class);
        assertThat(Connection.class.getMethod("remoteAddress").getReturnType())
                .isEqualTo(SocketAddress.class);
    }

    @Test
    void nothingOnTheSurfaceHandsOutAMapOrAnyOtherCollection() {
        assertThat(collectionsReturnedBy(Connection.class, ConnectionAttributes.class,
                ConnectionAttributes.Key.class, Connection.CloseListener.class))
                .as("a map handed out is a second way to write these attributes that no key's type "
                        + "parameter constrains")
                .isEmpty();
    }

    @Test
    void theMapCheckFindsAnAccessorThatHandsOneOut() {
        assertThat(collectionsReturnedBy(MutableMapFixture.class))
                .containsExactly("MutableMapFixture.all()");
    }

    private static List<String> collectionsReturnedBy(final Class<?>... types) {
        final List<String> found = new ArrayList<>();
        for (final Class<?> type : types) {
            for (final Method method : type.getMethods()) {
                if (method.getDeclaringClass() == Object.class) {
                    continue;
                }
                final Class<?> returned = method.getReturnType();
                if (Map.class.isAssignableFrom(returned)
                        || Collection.class.isAssignableFrom(returned)
                        || returned.isArray()) {
                    found.add(type.getSimpleName() + "." + method.getName() + "()");
                }
            }
        }
        return found;
    }

    /**
     * Derives the walk's roots from the package directory itself rather than from a hard-coded list:
     * a fifth public type added to {@code api.connection} joins the walk the moment its source file
     * exists, without anybody having to remember to add it here.
     */
    private static Class<?>[] apiConnectionRoots() throws IOException {
        final Path packageDir = Path.of(
                "src/main/java/de/splatgames/aether/connex/api/connection");
        assertThat(Files.isDirectory(packageDir))
                .as("fixture directory must exist: " + packageDir.toAbsolutePath())
                .isTrue();

        final List<Class<?>> roots = new ArrayList<>();
        try (Stream<Path> files = Files.list(packageDir)) {
            for (final Path file : files.filter(Files::isRegularFile)
                    .filter(candidate -> candidate.getFileName().toString().endsWith(".java"))
                    .filter(candidate -> !"package-info.java".equals(candidate.getFileName().toString()))
                    .toList()) {
                final String simpleName = file.getFileName().toString().replace(".java", "");
                final Class<?> topLevel;
                try {
                    topLevel = Class.forName(
                            "de.splatgames.aether.connex.api.connection." + simpleName);
                } catch (final ClassNotFoundException e) {
                    throw new IllegalStateException(
                            "Declared source file with no matching top-level class: " + file, e);
                }
                collectPublicNestedTypes(topLevel, roots);
            }
        }
        assertThat(roots)
                .as("must have derived at least one root type from " + packageDir)
                .isNotEmpty();
        return roots.toArray(new Class<?>[0]);
    }

    private static void collectPublicNestedTypes(final Class<?> type, final List<Class<?>> collected) {
        if (!collected.contains(type)) {
            collected.add(type);
        }
        for (final Class<?> nested : type.getClasses()) {
            if (nested.getDeclaringClass() == type && Modifier.isPublic(nested.getModifiers())) {
                collectPublicNestedTypes(nested, collected);
            }
        }
    }

    interface LeakyConnectionFixture {

        LeakyAttributesFixture attributes();
    }

    interface LeakyAttributesFixture {

        LeakyHolderFixture holder();
    }

    interface LeakyHolderFixture {

        ExecutorService executor();
    }

    interface GenericLeakFixture {

        List<ExecutorService> executors();
    }

    interface SocketChannelFixture {

        SocketChannel channel();
    }

    static class PublicFieldLeakFixture {

        public ExecutorService executor;
    }

    static class ProtectedAccessorLeakFixture {

        protected ExecutorService engine() {
            return null;
        }
    }

    interface GenericSupertypeLeakFixture extends Supplier<ExecutorService> {
    }

    interface BufferHoldingFixture {

        Packet<?> packet();
    }

    interface MutableMapFixture {

        Map<String, String> all();
    }

    private record SurfaceWalk(Set<Class<?>> visited, List<String> forbidden) {
    }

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
                    if (isEngineType(reached)) {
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
     * Collects every public or protected method, constructor and field declared anywhere in
     * {@code owner}'s own class-and-interface hierarchy (excluding {@link Object}), and the generic
     * supertypes each of those classes declares.
     *
     * <p>Two things a walk built only on {@link Class#getMethods()} misses. First, {@code getMethods}
     * is public-only, so a protected accessor - reachable to any subclass overriding it - reports
     * nothing; the declared forms, filtered on public-or-protected and walked up the hierarchy, see
     * it. Second, a type that names an engine type only in a generic supertype -
     * {@code interface X extends Supplier<ExecutorService>} - has no declared member whose reflected
     * type carries {@code ExecutorService} at all: no bridge method exists for an interface that
     * never overrides {@code get()}, and the inherited method's own generic return type, read off the
     * class that actually declares it, is the erased type variable. Only
     * {@link Class#getGenericInterfaces()} and {@link Class#getGenericSuperclass()} carry the real
     * type argument, which is why they are seeded into the walk as members of their own.
     */
    private static List<SurfaceMember> membersOf(final Class<?> owner) {
        final List<SurfaceMember> members = new ArrayList<>();
        final Set<Class<?>> hierarchy = new LinkedHashSet<>();
        collectHierarchy(owner, hierarchy);

        for (final Class<?> type : hierarchy) {
            final List<Type> supertypes = new ArrayList<>();
            final Type genericSuperclass = type.getGenericSuperclass();
            if (genericSuperclass != null) {
                supertypes.add(genericSuperclass);
            }
            supertypes.addAll(List.of(type.getGenericInterfaces()));
            if (!supertypes.isEmpty()) {
                members.add(new SurfaceMember(type.getSimpleName() + ".<supertype>", supertypes));
            }

            for (final Method method : type.getDeclaredMethods()) {
                if (!isPublicOrProtected(method.getModifiers())) {
                    continue;
                }
                final List<Type> types = new ArrayList<>();
                types.add(method.getGenericReturnType());
                types.addAll(List.of(method.getGenericParameterTypes()));
                types.addAll(List.of(method.getGenericExceptionTypes()));
                members.add(new SurfaceMember(type.getSimpleName() + "." + method.getName() + "()", types));
            }
            for (final Constructor<?> constructor : type.getDeclaredConstructors()) {
                if (!isPublicOrProtected(constructor.getModifiers())) {
                    continue;
                }
                final List<Type> types = new ArrayList<>();
                types.addAll(List.of(constructor.getGenericParameterTypes()));
                types.addAll(List.of(constructor.getGenericExceptionTypes()));
                members.add(new SurfaceMember(type.getSimpleName() + ".<init>()", types));
            }
            for (final Field field : type.getDeclaredFields()) {
                if (!isPublicOrProtected(field.getModifiers())) {
                    continue;
                }
                members.add(new SurfaceMember(type.getSimpleName() + "." + field.getName(),
                        List.of(field.getGenericType())));
            }
        }
        return members;
    }

    private static void collectHierarchy(final Class<?> type, final Set<Class<?>> collected) {
        if (type == null || type == Object.class || !collected.add(type)) {
            return;
        }
        collectHierarchy(type.getSuperclass(), collected);
        for (final Class<?> implemented : type.getInterfaces()) {
            collectHierarchy(implemented, collected);
        }
    }

    private static boolean isPublicOrProtected(final int modifiers) {
        return Modifier.isPublic(modifiers) || Modifier.isProtected(modifiers);
    }

    private static Set<Class<?>> rawTypesOf(final List<Type> types, final Set<Type> seen) {
        final Set<Class<?>> raw = new LinkedHashSet<>();
        for (final Type type : types) {
            if (!seen.add(type)) {
                continue;
            }
            switch (type) {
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
                case TypeVariable<?> variable -> raw.addAll(rawTypesOf(List.of(variable.getBounds()), seen));
                default -> {
                    // No other Type implementation exists in the JDK's reflective model.
                }
            }
        }
        return raw;
    }

    private static boolean isEngineType(final Class<?> type) {
        final String name = type.getName();
        if (ALLOWED_EXACT_TYPES.contains(name)) {
            return false;
        }
        for (final String prefix : ALLOWED_PACKAGE_PREFIXES) {
            if (name.startsWith(prefix)) {
                for (final Class<?> engineSupertype : ENGINE_SUPERTYPES) {
                    if (engineSupertype.isAssignableFrom(type)) {
                        return true;
                    }
                }
                return false;
            }
        }
        return true;
    }

    private record SurfaceMember(String name, List<Type> types) {
    }
}
