package de.splatgames.aether.connex.api.packet;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What the marker declares, and where the guarantee it is often credited with actually lives.
 *
 * <p>Both checks are reflective, and a reflective check that finds nothing is worth nothing unless
 * something is shown to trip it. Each assertion that a set is empty is therefore paired with a
 * fixture the same inspection does flag.
 */
class PacketListenerTest {

    @Test
    void declaresNoMethodAtAllSoNothingAtThisLevelCanBeDefaulted() {
        assertThat(PacketListener.class.getDeclaredMethods()).isEmpty();
        assertThat(defaultMethodNamesOf(PacketListener.class)).isEmpty();
    }

    @Test
    void inheritsNoMethodEitherBecauseItExtendsNothingThatCouldSupplyOne() {
        // getDeclaredMethods() above sees only what this interface writes down. A supertype with a
        // default method would be inherited by every listener in every protocol while that
        // assertion stayed green, so the absence of a supertype is what makes it mean anything.
        assertThat(PacketListener.class.getInterfaces()).isEmpty();
    }

    @Test
    void aListenerInterfaceExtendingPacketListenerInheritsZeroAbstractMethodsFromIt() {
        // The three assertions below this one are about AProtocolsOwnListener's own methods and
        // would hold identically if PacketListener were an unrelated empty marker it merely happened
        // to extend. This one is the assertion that actually depends on PacketListener itself: it
        // walks AProtocolsOwnListener's methods and keeps only the ones PacketListener declared, so
        // it fails the moment PacketListener gains an abstract method that every listener would then
        // inherit unasked.
        final List<String> abstractMethodsInheritedFromPacketListener =
                Arrays.stream(AProtocolsOwnListener.class.getMethods())
                        .filter(method -> method.getDeclaringClass() == PacketListener.class)
                        .filter(method -> !method.isDefault())
                        .map(Method::getName)
                        .toList();

        assertThat(abstractMethodsInheritedFromPacketListener).isEmpty();
    }

    @Test
    void theCompileErrorGuaranteeBelongsToThePerProtocolListenerAUserWritesRatherThanToThisMarker() {
        // This marker contributes nothing to the listener below: every method that makes adding a
        // packet a compile error is declared by the protocol's own interface. What this unit
        // delivers is the shape that permits the guarantee, and recording the guarantee itself as
        // met here would be recording someone else's work.
        assertThat(PacketListener.class.getDeclaredMethods()).isEmpty();

        assertThat(abstractMethodNamesOf(AProtocolsOwnListener.class))
                .containsExactlyInAnyOrder("onLoginRequest", "onLoginSuccess");
        assertThat(defaultMethodNamesOf(AProtocolsOwnListener.class)).isEmpty();
        assertThat(AProtocolsOwnListener.class.getInterfaces())
                .containsExactly(PacketListener.class);
    }

    @Test
    void theDefaultMethodInspectionActuallyFlagsAListenerThatWouldSwallowAPacket() {
        // Without this, the assertions above that no default method exists would pass just as well
        // against an inspection that can never report one.
        assertThat(defaultMethodNamesOf(AListenerThatSwallowsAPacket.class))
                .containsExactly("onLoginSuccess");
        assertThat(abstractMethodNamesOf(AListenerThatSwallowsAPacket.class))
                .containsExactly("onLoginRequest");
    }

    @Test
    void isNotSealedBecauseAProtocolDeclaresItsOwnListenersInAModuleThisOneCannotName() {
        assertThat(PacketListener.class.isSealed()).isFalse();
    }

    private static List<String> defaultMethodNamesOf(final Class<?> type) {
        return Arrays.stream(type.getDeclaredMethods())
                .filter(method -> !method.isSynthetic())
                .filter(Method::isDefault)
                .map(Method::getName)
                .toList();
    }

    private static List<String> abstractMethodNamesOf(final Class<?> type) {
        return Arrays.stream(type.getDeclaredMethods())
                .filter(method -> !method.isSynthetic())
                .filter(method -> !method.isDefault())
                .map(Method::getName)
                .toList();
    }

    /**
     * The interface a protocol author writes: one abstract method per packet, no default and no
     * catch-all. Adding a packet to this phase adds a method here, and every implementation stops
     * compiling until it answers for it.
     */
    private interface AProtocolsOwnListener extends PacketListener {

        void onLoginRequest(Object packet);

        void onLoginSuccess(Object packet);
    }

    /**
     * The mistake the marker's documentation warns against, kept here so the inspection that has to
     * catch it can be shown catching it.
     */
    private interface AListenerThatSwallowsAPacket extends PacketListener {

        void onLoginRequest(Object packet);

        default void onLoginSuccess(final Object packet) {
            // A packet nobody handles, and a build that stays green about it.
        }
    }
}
