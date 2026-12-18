package de.splatgames.aether.connex.examples.hello.codec;

import de.splatgames.aether.connex.examples.hello.HelloProtocol;
import de.splatgames.aether.connex.examples.hello.packet.InitiatorBoundGreetingPacket;
import de.splatgames.aether.connex.examples.hello.packet.AcceptorBoundHelloPacket;
import de.splatgames.aether.connex.testkit.codec.CodecProperties;
import org.junit.jupiter.api.Test;

import java.util.random.RandomGenerator;

// This is the first user-written codec pair in the repository, and this example exists to be
// copied, so a worked call to CodecProperties.checkAll belongs here rather than being left implicit.
// Round trip and split invariance are what a codec author notices missing; canonicity and progress
// are the two the standard calls out as easy to skip - a codec that has never been made to answer a
// byte sequence it did not write itself has never actually been asked either question.
class HelloAndGreetingCodecsSatisfyTheFourPropertiesTest {

    @Test
    void theHelloCodecSatisfiesTheFourProperties() {
        CodecProperties.checkAll(AcceptorBoundHelloCodec.HELLO_CODEC,
                HelloAndGreetingCodecsSatisfyTheFourPropertiesTest::aName);
    }

    @Test
    void theGreetingCodecSatisfiesTheFourProperties() {
        CodecProperties.checkAll(InitiatorBoundGreetingCodec.CODEC,
                HelloAndGreetingCodecsSatisfyTheFourPropertiesTest::aGreeting);
    }

    /**
     * Produces a name whose UTF-8 form never exceeds {@link HelloProtocol#LARGEST_NAME} bytes, one
     * ASCII character to a byte, so every generated value is one the hello's codec actually accepts.
     */
    private static AcceptorBoundHelloPacket aName(final RandomGenerator random) {
        return new AcceptorBoundHelloPacket(asciiOfLength(random, HelloProtocol.LARGEST_NAME));
    }

    /**
     * Produces a greeting whose UTF-8 form never exceeds the greeting codec's own read limit, drawn
     * the same way {@link #aName(RandomGenerator)} draws a name.
     */
    private static InitiatorBoundGreetingPacket aGreeting(final RandomGenerator random) {
        // The greeting codec's own limit is HelloProtocol.LARGEST_GREETING; a name's limit times two
        // plus the fixed "Hello, " and "!" this example wraps every name in is comfortably under it,
        // so reusing the name's own bound keeps this generator honest without reaching for that field.
        return new InitiatorBoundGreetingPacket(asciiOfLength(random, HelloProtocol.LARGEST_NAME));
    }

    private static String asciiOfLength(final RandomGenerator random, final int maxLength) {
        final int length = random.nextInt(maxLength + 1);
        final StringBuilder built = new StringBuilder(length);
        for (int index = 0; index < length; index++) {
            built.append((char) ('a' + random.nextInt(26)));
        }
        return built.toString();
    }
}
