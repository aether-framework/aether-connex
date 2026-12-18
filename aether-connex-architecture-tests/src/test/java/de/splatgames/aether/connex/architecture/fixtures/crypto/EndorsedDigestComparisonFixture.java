package de.splatgames.aether.connex.architecture.fixtures.crypto;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

// The use side of the very packages the two rules forbid implementing in. MessageDigest sits in
// java.security beside MessageDigestSpi, and the standard names MessageDigest.isEqual as the thing
// to call rather than write, so a rule that reported this fixture would forbid what it exists to
// require.
public final class EndorsedDigestComparisonFixture {

    private EndorsedDigestComparisonFixture() {
    }

    public static boolean sameDigest(final byte[] first, final byte[] second)
            throws NoSuchAlgorithmException {
        final MessageDigest digest = MessageDigest.getInstance("SHA-256");
        return MessageDigest.isEqual(digest.digest(first), digest.digest(second));
    }
}
