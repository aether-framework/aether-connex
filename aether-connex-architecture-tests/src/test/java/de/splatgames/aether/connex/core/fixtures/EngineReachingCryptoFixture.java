package de.splatgames.aether.connex.core.fixtures;

import de.splatgames.aether.connex.crypto.CryptoStage;

// Sits where the engine sits and names the module the engine must not name. One signature is the
// whole fixture: what the rule reports is a compiled dependency, and a return type is one.
public final class EngineReachingCryptoFixture {

    private EngineReachingCryptoFixture() {
    }

    public static CryptoStage stage() {
        return handover -> null;
    }
}
