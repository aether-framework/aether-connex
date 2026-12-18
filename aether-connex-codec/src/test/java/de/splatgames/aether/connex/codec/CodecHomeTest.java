package de.splatgames.aether.connex.codec;

import de.splatgames.aether.connex.api.codec.Codec;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CodecHomeTest {

    @Test
    void theCodecThisModuleCompilesAgainstIsThePublishedApiOne() {
        assertThat(Codec.class.getPackageName())
                .isEqualTo("de.splatgames.aether.connex.api.codec");
        assertThat(Codec.class.isInterface()).isTrue();
    }

    @Test
    void thisModuleDeclaresNoTypeCalledCodecThatCouldShadowIt() {
        assertThatThrownBy(() -> Class.forName("de.splatgames.aether.connex.codec.Codec"))
                .as("a second Codec in this package would be picked up unqualified by every source "
                        + "file here that has no import for the published one, and the two would "
                        + "drift without a compiler error")
                .isInstanceOf(ClassNotFoundException.class)
                .hasMessageContaining("de.splatgames.aether.connex.codec.Codec");
    }
}
