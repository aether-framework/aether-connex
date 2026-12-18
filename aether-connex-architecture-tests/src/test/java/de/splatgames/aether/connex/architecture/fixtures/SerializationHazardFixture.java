package de.splatgames.aether.connex.architecture.fixtures;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.Serializable;

/**
 * A deliberate violation of {@code noJavaSerialization}, shaped after the exact hazard the rule
 * exists to catch: a method named {@code readObject} that does not match the JDK's hook signature
 * and instead opens an {@link ObjectInputStream} on attacker-controlled bytes.
 *
 * <p>This class also implements {@link Serializable} and declares a correctly-shaped hook,
 * {@link #readObject(ObjectInputStream)}, so that a passing build proves the exemption is granted
 * per member rather than per class: the hook is allowed, the hazard method below is not, even
 * though both live on the same {@code Serializable} type.
 */
public final class SerializationHazardFixture implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * The exact JDK hook signature, exempt from {@code noJavaSerialization}.
     */
    private void readObject(final ObjectInputStream in) throws IOException, ClassNotFoundException {
        in.defaultReadObject();
    }

    /**
     * The hazard: shares the hook's name but not its signature, and opens a stream on attacker bytes.
     * Not exempt, and that is the point of this fixture.
     */
    public static Object readObject(final byte[] bytes) throws IOException, ClassNotFoundException {
        try (ObjectInputStream stream = new ObjectInputStream(new ByteArrayInputStream(bytes))) {
            return stream.readObject();
        }
    }
}
