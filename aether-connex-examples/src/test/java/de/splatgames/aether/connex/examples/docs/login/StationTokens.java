package de.splatgames.aether.connex.examples.docs.login;

import de.splatgames.aether.connex.examples.docs.station.Login;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.Map;

/** The tokens of the known stations, kept only as hashes. */
// @start region="let-only-known-peers-in-tokens"
public final class StationTokens {

    private static final byte[] NO_STATION = new byte[32];

    private final Map<String, byte[]> hashes = new HashMap<>();

    public StationTokens(Map<String, String> tokens) {
        tokens.forEach((station, token) ->
                this.hashes.put(station, hash(token)));
    }

    public boolean isKnown(Login login) {
        byte[] expected =
                this.hashes.getOrDefault(login.station(), NO_STATION);
        return MessageDigest.isEqual(expected, hash(login.token()));
    }

    private static byte[] hash(String token) {
        try {
            return MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException(missing);
        }
    }
}
// @end
