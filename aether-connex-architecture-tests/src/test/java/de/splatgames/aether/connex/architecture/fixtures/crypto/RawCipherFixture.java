package de.splatgames.aether.connex.architecture.fixtures.crypto;

import javax.crypto.Cipher;
import javax.crypto.NoSuchPaddingException;
import java.security.NoSuchAlgorithmException;

// Drives a raw cipher engine, which is how a construction gets assembled by hand: a mode, a
// padding and, one line later, an initialization vector somebody has to get right. The whole
// point of the rule this fixture breaks is that assembling one here is out of scope, however
// audited the engine underneath happens to be.
public final class RawCipherFixture {

    private RawCipherFixture() {
    }

    public static Cipher cipher() throws NoSuchAlgorithmException, NoSuchPaddingException {
        return Cipher.getInstance("AES/GCM/NoPadding");
    }
}
