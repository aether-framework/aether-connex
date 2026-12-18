package de.splatgames.aether.connex.api.connection;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The application's own state hanging off one connection, reached through typed keys.
 *
 * <p>A protocol handler almost always has something to remember between packets - who logged in,
 * which version was negotiated, when the last keep-alive came back - and that something belongs to
 * one connection rather than to the handler, which may serve many. This is where it goes. The
 * framework never reads anything out of it and never writes anything into it; it hands each
 * connection an empty one and leaves it alone.
 *
 * <h2>Keys, not names</h2>
 *
 * <p>A {@link Key} is the identity, and its name is only what a diagnostic prints. Two keys created
 * with the same name are two different keys, so two libraries that both call something
 * {@code "session"} do not collide, and there is no global table of names for them to collide in.
 * The intended shape is a {@code private static final} key beside the code that uses it, which also
 * makes the value's type a compile-time fact rather than a cast at every read.
 *
 * <h2>No map comes out of here</h2>
 *
 * <p>There is no accessor returning a {@link Map}, and there is not going to be one. A map handed
 * out is a second way to write these attributes that no key's type parameter constrains - a
 * {@code put} of a {@code Long} under a key declared for a {@code String} compiles through a raw
 * {@code Map}, exactly as a raw-typed {@link Key} passed to {@link #set(Key, Object)} does. Every
 * {@link Key} carries the {@link Class} of the value it names, so {@link #set(Key, Object)} checks
 * the value against it and refuses one of the wrong type at the point it was stored, naming the key
 * and both types in the message; nothing here waits for {@link #get(Key)} to fail on a later
 * connection, in a different thread, on a stack trace that never mentions the mistake. The four
 * methods below are the whole surface, and each of them names a key whose type parameter is the
 * value's type.
 *
 * <h2>Thread safety</h2>
 *
 * <p>Safe from any thread. Attributes are written from the event loop by handlers and read from
 * application threads that hold the connection, so this is one of the few places in this framework
 * that coordinates at all - the rule against coordination applies to the per-packet lookup path,
 * which this is not on. Nothing here allocates per packet, because nothing here is called per
 * packet unless the application chooses to.
 *
 * <p>Each single call is atomic. A {@link #get(Key)} followed by a {@link #set(Key, Object)} is
 * two calls and is not: if two threads may both install a value under one key, deciding which of
 * them wins is the caller's to arrange, and the usual answer is to set it once from the event loop
 * before anything else can look.
 *
 * {@snippet lang=java :
 * public final class LoginHandler implements LoginListener {
 *
 *     private static final ConnectionAttributes.Key<String> ACCOUNT =
 *             ConnectionAttributes.Key.of("account", String.class);
 *
 *     private final Connection connection;
 *
 *     public LoginHandler(Connection connection) {
 *         this.connection = connection;
 *     }
 *
 *     @Override
 *     public void onLoginRequest(LoginRequest packet) {
 *         this.connection.attributes().set(ACCOUNT, packet.username());
 *     }
 *
 *     @Override
 *     public void onChatMessage(ChatMessage packet) {
 *         String account = this.connection.attributes().get(ACCOUNT);   // typed by the key
 *         if (account == null) {
 *             this.connection.close();   // spoke before logging in
 *             return;
 *         }
 *         chat.broadcast(account, packet.text());
 *     }
 * }
 * }
 *
 * @author Erik Pförtner
 * @see Connection#attributes()
 * @since 0.1.0
 */
public final class ConnectionAttributes {

    /**
     * The values, keyed by the key instance itself rather than by its name, so that two keys named
     * alike stay apart. A concurrent map because a handler on the event loop and an application
     * thread holding the connection write here without knowing about each other.
     */
    private final Map<Key<?>, Object> values = new ConcurrentHashMap<>();

    /**
     * Builds an empty set of attributes.
     *
     * <p>Public because whatever builds a connection has to build one of these for it, and that
     * happens outside this module.
     */
    public ConnectionAttributes() {
    }

    /**
     * Returns the value stored under the given key, or {@code null} if nothing is stored under it.
     *
     * <p>The cast below is safe rather than merely unchecked: {@link #set(Key, Object)} is the only
     * way anything reaches {@link #values}, and it already checked the value against
     * {@link Key#type()} before storing it, so a value found under {@code key} is never anything
     * else.
     *
     * @param key the key the value was stored under
     * @param <T> the type of the value, which the key names
     * @return the value stored under that key, or {@code null} if there is none
     * @throws NullPointerException if the key is {@code null}
     */
    @SuppressWarnings("unchecked")
    public <T> @Nullable T get(final @NotNull Key<T> key) {
        Objects.requireNonNull(key, "key");
        return (T) this.values.get(key);
    }

    /**
     * Stores a value under the given key, replacing whatever was there.
     *
     * <p>A {@code null} value is refused rather than treated as a removal: "stored as nothing" and
     * "not stored" would then be the same state reached two ways, and a caller reading
     * {@link #get(Key)} could not tell which of them it was looking at.
     * {@link #remove(Key)} is how a value is taken back out.
     *
     * <p>The value is also checked against {@link Key#type()} before it is stored. A key's type
     * parameter constrains every caller that compiles against it, but a raw-typed {@code Key} does
     * not compile-check at all, and this is the one place that mistake can still be caught - at the
     * point it was made, naming the key and both types, rather than inside a later {@link #get(Key)}
     * on a different connection and a different thread.
     *
     * @param key   the key to store the value under
     * @param value the value to store
     * @param <T>   the type of the value, which the key names
     * @throws NullPointerException if the key or the value is {@code null}
     * @throws ClassCastException   if the value is not an instance of {@link Key#type()}
     */
    public <T> void set(final @NotNull Key<T> key, final @NotNull T value) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(value, "value");
        if (!key.type().isInstance(value)) {
            throw new ClassCastException("Attribute key '" + key.name() + "' stores a "
                    + key.type().getName() + ", but was given a " + value.getClass().getName() + ".");
        }
        this.values.put(key, value);
    }

    /**
     * Removes the value stored under the given key and returns what was there.
     *
     * @param key the key to remove the value of
     * @param <T> the type of the value, which the key names
     * @return the value that was stored under that key, or {@code null} if there was none
     * @throws NullPointerException if the key is {@code null}
     */
    @SuppressWarnings("unchecked")
    public <T> @Nullable T remove(final @NotNull Key<T> key) {
        Objects.requireNonNull(key, "key");
        return (T) this.values.remove(key);
    }

    /**
     * Returns whether anything is stored under the given key.
     *
     * <p>Worth having beside {@link #get(Key)} only because a value is never {@code null}: this
     * answers the same question a null check would, without a caller having to know that.
     *
     * @param key the key to look for
     * @return {@code true} if a value is stored under that key
     * @throws NullPointerException if the key is {@code null}
     */
    public boolean contains(final @NotNull Key<?> key) {
        Objects.requireNonNull(key, "key");
        return this.values.containsKey(key);
    }

    /**
     * Returns how many attributes are set, and deliberately not what they are.
     *
     * <p>An attribute holds whatever the application put there, which on a connection is routinely
     * a session token, an address or a name that a log line has no business repeating. A count says
     * enough to tell an empty set of attributes from a full one while a log line quoting a
     * connection stays free of whatever the application is keeping on it.
     *
     * @return a description naming the number of attributes set
     */
    @Override
    public @NotNull String toString() {
        return "ConnectionAttributes(" + this.values.size() + " set)";
    }

    /**
     * The identity of one attribute, and the type of the value stored under it.
     *
     * <p>A key is created once and held in a {@code static final} field beside the code that reads
     * it. Its identity is the instance: two keys created with the same name are different keys and
     * do not see each other's values, which is what keeps two libraries that both wanted the name
     * {@code "session"} out of each other's way. The name exists so that a key printed into a
     * diagnostic reads as something a developer chose.
     *
     * <p>The type parameter is what makes {@link ConnectionAttributes#get(Key)} return the right
     * type without a cast at the call site, and it is backed by a real {@link Class} rather than
     * trusted on the compiler's word alone: {@link #type()} is what
     * {@link ConnectionAttributes#set(Key, Object)} checks a value against before it is stored, so a
     * raw-typed {@code Key} carrying the wrong value fails at that call rather than inside some later
     * {@link ConnectionAttributes#get(Key)}, on a different connection, in a different thread.
     *
     * <h2>Thread safety</h2>
     *
     * <p>Immutable, and therefore safe to share between connections and threads. One key is
     * normally shared by every connection an application serves; the values under it are not.
     *
     * {@snippet lang=java :
     * private static final ConnectionAttributes.Key<String> ACCOUNT =
     *         ConnectionAttributes.Key.of("account", String.class);
     *
     * private static final ConnectionAttributes.Key<Integer> PROTOCOL_VERSION =
     *         ConnectionAttributes.Key.of("protocolVersion", Integer.class);
     * }
     *
     * @param <T> the type of the value stored under this key
     * @author Erik Pförtner
     * @see ConnectionAttributes
     * @since 0.1.0
     */
    public static final class Key<T> {

        /**
         * What a diagnostic prints this key as. Not the identity: two keys with this same name are
         * two keys, which is the whole reason a name is allowed to be anything a developer likes.
         */
        private final String name;

        /**
         * What {@link ConnectionAttributes#set(Key, Object)} checks a value against before storing
         * it, so a value that reaches {@link ConnectionAttributes#get(Key)} is always this type.
         */
        private final Class<T> type;

        /**
         * Binds the key to its name and its type. Private because {@link #of(String, Class)} is
         * where both are checked, and a public constructor would be the way in that skipped it.
         *
         * @param name the key's name, already validated
         * @param type the type of the value stored under this key
         */
        private Key(final @NotNull String name, final @NotNull Class<T> type) {
            this.name = name;
            this.type = type;
        }

        /**
         * Returns a new key with the given name and value type.
         *
         * <p>A new one on every call, so two calls with the same name produce two keys that do not
         * see each other's values.
         *
         * @param name the name a diagnostic prints this key as, non-blank
         * @param type the type of the value stored under this key
         * @param <T>  the type of the value stored under this key
         * @return a new key
         * @throws NullPointerException     if the name or the type is {@code null}
         * @throws IllegalArgumentException if the name is blank
         */
        public static <T> @NotNull Key<T> of(final @NotNull String name, final @NotNull Class<T> type) {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(type, "type");
            if (name.isBlank()) {
                throw new IllegalArgumentException(
                        "An attribute key name must not be blank, because it is what a diagnostic "
                                + "prints the key as.");
            }
            return new Key<>(name, type);
        }

        /**
         * Returns the name this key prints as.
         *
         * @return the key's name, never blank
         */
        public @NotNull String name() {
            return this.name;
        }

        /**
         * Returns the type of the value stored under this key.
         *
         * <p>What {@link ConnectionAttributes#set(Key, Object)} checks a value against before
         * storing it, and what makes that check possible at all for a key built from a raw type.
         *
         * @return the key's value type
         */
        public @NotNull Class<T> type() {
            return this.type;
        }

        /**
         * Returns the name, so a key interpolated into a message reads as the name a developer
         * chose.
         *
         * @return the key's name
         */
        @Override
        public @NotNull String toString() {
            return this.name;
        }
    }
}
