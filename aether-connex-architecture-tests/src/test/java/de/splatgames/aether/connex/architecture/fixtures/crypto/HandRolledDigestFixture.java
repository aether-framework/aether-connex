package de.splatgames.aether.connex.architecture.fixtures.crypto;

import java.security.MessageDigestSpi;

// Extends the service provider interface behind java.security.MessageDigest, which is what
// supplying a digest of one's own looks like. Every method throws: what the rule has to see is the
// declaration, and a fixture that computed anything would be the cryptography this repository does
// not write.
public final class HandRolledDigestFixture extends MessageDigestSpi {

    @Override
    protected void engineUpdate(final byte input) {
        throw new UnsupportedOperationException("A fixture implements nothing.");
    }

    @Override
    protected void engineUpdate(final byte[] input, final int offset, final int length) {
        throw new UnsupportedOperationException("A fixture implements nothing.");
    }

    @Override
    protected byte[] engineDigest() {
        throw new UnsupportedOperationException("A fixture implements nothing.");
    }

    @Override
    protected void engineReset() {
        throw new UnsupportedOperationException("A fixture implements nothing.");
    }
}
