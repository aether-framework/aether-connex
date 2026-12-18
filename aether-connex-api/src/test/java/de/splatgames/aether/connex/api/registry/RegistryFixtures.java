package de.splatgames.aether.connex.api.registry;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;

import java.io.IOException;
import java.io.InputStream;

final class RegistryFixtures {

    private RegistryFixtures() {
    }

    // Factories rather than constants: an equality test has to be able to give two independent
    // builds two independently constructed codecs and see them compare equal anyway.
    static Codec<LoginRequest> loginCodec() {
        return new LoginCodec();
    }

    static Codec<ChatMessage> chatCodec() {
        return new ChatCodec();
    }

    static Codec<DeliveredEnvelope> envelopeCodec() {
        return new EnvelopeCodec();
    }

    static Codec<Job> jobCodec() {
        return new JobCodec();
    }

    static Codec<StringTask> taskCodec() {
        return new TaskCodec();
    }

    static Codec<InheritedGreeting> inheritedCodec() {
        return new InheritedCodec();
    }

    // Its own class is generic, so no decoded type is written to its class file and the check that
    // pairs a codec with its packet has nothing to contradict. Registered, never run.
    static <T> Codec<T> anyCodec() {
        return new AnyCodec<>();
    }

    // Loading VanishingPacket in a loader that refuses VanishingListener is how a scanner meets a
    // class whose optional dependency is absent, without this module needing an absent dependency
    // of its own: the packet defines and verifies, and only reading its signature reaches the
    // listener, which by then cannot be loaded.
    static Class<?> packetWhoseListenerCannotBeLoaded() {
        final ClassLoader loader = new HidingClassLoader(RegistryFixtures.class.getClassLoader(),
                VanishingListener.class.getName(), VanishingPacket.class.getName());
        try {
            return loader.loadClass(VanishingPacket.class.getName());
        } catch (final ClassNotFoundException e) {
            throw new IllegalStateException("The fixture's own class file must be loadable.", e);
        }
    }

    interface LoginListener extends PacketListener {

        void onLoginRequest(LoginRequest packet);
    }

    interface AdminLoginListener extends LoginListener {
    }

    interface ChatListener extends PacketListener {

        void onChatMessage(ChatMessage packet);
    }

    record LoginRequest(String user) implements Packet<LoginListener> {

        @Override
        public void write(final PacketBuffer buffer) {
            buffer.writeString(this.user);
        }

        @Override
        public void handle(final LoginListener listener) {
            listener.onLoginRequest(this);
        }
    }

    record ChatMessage(String text) implements Packet<ChatListener> {

        @Override
        public void write(final PacketBuffer buffer) {
            buffer.writeString(this.text);
        }

        @Override
        public void handle(final ChatListener listener) {
            listener.onChatMessage(this);
        }
    }

    // Reaches Packet through an abstract superclass, so a one-level scan of getGenericInterfaces()
    // finds nothing here and the binding has to be resolved through the hierarchy.
    abstract static class Envelope<L extends PacketListener> implements Packet<L> {

        @Override
        public void write(final PacketBuffer buffer) {
        }
    }

    static final class DeliveredEnvelope extends Envelope<ChatListener> {

        @Override
        public void handle(final ChatListener listener) {
            listener.onChatMessage(new ChatMessage("delivered"));
        }
    }

    // Still generic two levels below Packet, so no concrete listener is written to its class file.
    static final class OpenEnvelope<L extends PacketListener> extends Envelope<L> {

        @Override
        public void handle(final L listener) {
        }
    }

    // Binds a concrete listener, unlike Envelope itself, so registering this class exercises
    // AC1014 alone: nothing here is still generic, and the only thing wrong with it is that no
    // instance of it can ever exist.
    abstract static class AbstractChatEnvelope extends Envelope<ChatListener> {
    }

    // The other shape AC1014 refuses: an interface can bind Packet's type argument concretely and
    // still have no instance of its own, the same way an abstract class does.
    interface ChatEnvelopePacket extends Packet<ChatListener> {
    }

    interface JobHandler<T> extends PacketListener {

        void onJob(T job);
    }

    // Binds JobHandler's own type argument, so a registration can name a listener class token
    // without a cast while the packet's binding is still a parameterized type.
    interface StringJobHandler extends JobHandler<String> {
    }

    record Job(String name) implements Packet<JobHandler<String>> {

        @Override
        public void write(final PacketBuffer buffer) {
            buffer.writeString(this.name);
        }

        @Override
        public void handle(final JobHandler<String> listener) {
            listener.onJob(this.name);
        }
    }

    abstract static class Task<T> implements Packet<JobHandler<T>> {

        @Override
        public void write(final PacketBuffer buffer) {
        }
    }

    static final class StringTask extends Task<String> {

        @Override
        public void handle(final JobHandler<String> listener) {
            listener.onJob("task");
        }
    }

    // Binds its listener on a superclass that is not generic at all, so the supertype the class file
    // records is a plain Class rather than a parameterized type.
    static class Greeting implements Packet<ChatListener> {

        @Override
        public void write(final PacketBuffer buffer) {
        }

        @Override
        public void handle(final ChatListener listener) {
            listener.onChatMessage(new ChatMessage("greeting"));
        }
    }

    static final class InheritedGreeting extends Greeting {
    }

    // Implements Packet raw, which is what a class compiled against an older, non-generic Packet
    // leaves behind: the class file records the interface with no type argument at all.
    @SuppressWarnings("rawtypes")
    static final class RawPacket implements Packet {

        @Override
        public void write(final PacketBuffer buffer) {
        }

        @Override
        public void handle(final PacketListener listener) {
        }
    }

    static final class HandWrittenLoginCodec implements Codec<LoginRequest> {

        @Override
        public void encode(final PacketBuffer buffer, final LoginRequest value) {
            buffer.writeString(value.user());
        }

        @Override
        public LoginRequest decode(final PacketBuffer buffer) {
            return new LoginRequest(buffer.readString(16));
        }
    }

    private record LoginCodec() implements Codec<LoginRequest> {

        @Override
        public void encode(final PacketBuffer buffer, final LoginRequest value) {
            buffer.writeString(value.user());
        }

        @Override
        public LoginRequest decode(final PacketBuffer buffer) {
            return new LoginRequest(buffer.readString(16));
        }
    }

    private record ChatCodec() implements Codec<ChatMessage> {

        @Override
        public void encode(final PacketBuffer buffer, final ChatMessage value) {
            buffer.writeString(value.text());
        }

        @Override
        public ChatMessage decode(final PacketBuffer buffer) {
            return new ChatMessage(buffer.readString(64));
        }
    }

    private record EnvelopeCodec() implements Codec<DeliveredEnvelope> {

        @Override
        public void encode(final PacketBuffer buffer, final DeliveredEnvelope value) {
        }

        @Override
        public DeliveredEnvelope decode(final PacketBuffer buffer) {
            return new DeliveredEnvelope();
        }
    }

    private record JobCodec() implements Codec<Job> {

        @Override
        public void encode(final PacketBuffer buffer, final Job value) {
            buffer.writeString(value.name());
        }

        @Override
        public Job decode(final PacketBuffer buffer) {
            return new Job(buffer.readString(16));
        }
    }

    private record TaskCodec() implements Codec<StringTask> {

        @Override
        public void encode(final PacketBuffer buffer, final StringTask value) {
        }

        @Override
        public StringTask decode(final PacketBuffer buffer) {
            return new StringTask();
        }
    }

    private record InheritedCodec() implements Codec<InheritedGreeting> {

        @Override
        public void encode(final PacketBuffer buffer, final InheritedGreeting value) {
        }

        @Override
        public InheritedGreeting decode(final PacketBuffer buffer) {
            return new InheritedGreeting();
        }
    }

    interface VanishingListener extends PacketListener {

        void onVanishing(VanishingPacket packet);
    }

    record VanishingPacket() implements Packet<VanishingListener> {

        @Override
        public void write(final PacketBuffer buffer) {
        }

        @Override
        public void handle(final VanishingListener listener) {
            listener.onVanishing(this);
        }
    }

    private static final class HidingClassLoader extends ClassLoader {

        private final String hidden;

        private final String defined;

        HidingClassLoader(final ClassLoader parent, final String hidden, final String defined) {
            super(parent);
            this.hidden = hidden;
            this.defined = defined;
        }

        @Override
        protected Class<?> loadClass(final String name, final boolean resolve)
                throws ClassNotFoundException {
            if (this.hidden.equals(name)) {
                throw new ClassNotFoundException(name);
            }
            if (!this.defined.equals(name)) {
                return super.loadClass(name, resolve);
            }
            final Class<?> already = findLoadedClass(name);
            if (already != null) {
                return already;
            }
            // Defined here rather than delegated, so that reading the class's signature resolves
            // through this loader and reaches the refusal above.
            try (InputStream bytes = getParent()
                    .getResourceAsStream(name.replace('.', '/') + ".class")) {
                if (bytes == null) {
                    throw new ClassNotFoundException(name);
                }
                final byte[] content = bytes.readAllBytes();
                return defineClass(name, content, 0, content.length);
            } catch (final IOException e) {
                throw new ClassNotFoundException(name, e);
            }
        }
    }

    private record AnyCodec<T>() implements Codec<T> {

        @Override
        public void encode(final PacketBuffer buffer, final T value) {
        }

        @Override
        public T decode(final PacketBuffer buffer) {
            throw new UnsupportedOperationException("This fixture is registered, never run.");
        }
    }
}
