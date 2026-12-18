package de.splatgames.aether.connex.api.codec;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.buffer.Writable;
import org.jetbrains.annotations.NotNull;

/**
 * The codec {@link Codec#decoding(Class, Decoder)} returns: a value's own write paired with a given
 * read.
 *
 * <p>Package-private and named, rather than an anonymous class, for one reason: an anonymous class
 * compiled inside {@code Codec.decoding} is one class file shared by every call to that factory,
 * generic over whichever type each call bound it to, and a class file cannot record a binding that
 * differs per instance.
 * {@link de.splatgames.aether.connex.api.registry.PacketRegistry}'s own {@code AC1008} check reads
 * that binding reflectively for a hand-written codec, and reading nothing back for every
 * factory-built one made the check silently do nothing for this whole shape of codec. Naming the
 * type at each construction and implementing {@link Bound} is how one instance answers the question
 * its shared class file cannot.
 *
 * @param <T> the type this codec writes and reads
 */
final class DecodingCodec<T extends Writable> implements Codec<T>, Bound<T> {

    private final @NotNull Class<T> type;

    private final @NotNull Decoder<T> decoder;

    /**
     * Creates a codec pairing a value's own write with the given read.
     *
     * @param type    the exact type this codec decodes, reported through {@link #decodedType()}
     * @param decoder the read half, called by {@link #decode}
     */
    DecodingCodec(final @NotNull Class<T> type, final @NotNull Decoder<T> decoder) {
        this.type = type;
        this.decoder = decoder;
    }

    @Override
    public void encode(final @NotNull PacketBuffer buffer, final @NotNull T value) {
        value.write(buffer);
    }

    @NotNull
    @Override
    public T decode(final @NotNull PacketBuffer buffer) {
        return this.decoder.decode(buffer);
    }

    @NotNull
    @Override
    public Class<T> decodedType() {
        return this.type;
    }

    /**
     * Names the decoded type rather than the default identity hash, so a diagnostic naming this
     * codec - {@code AC4011}'s trailing-bytes refusal, or a null decode's message - points somewhere
     * an operator can read rather than at {@code DecodingCodec@6d06d69c}.
     *
     * @return a rendering naming the type this codec decodes
     */
    @Override
    public String toString() {
        return "Codec.decoding(" + this.type.getName() + ")";
    }
}
