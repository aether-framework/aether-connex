package de.splatgames.aether.connex.api.connection;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ConnectionAttributesTest {

    private static final ConnectionAttributes.Key<String> ACCOUNT =
            ConnectionAttributes.Key.of("account", String.class);
    private static final ConnectionAttributes.Key<Integer> VERSION =
            ConnectionAttributes.Key.of("protocolVersion", Integer.class);

    @Test
    void aBlankKeyNameIsRefusedNamingWhatTheNameIsFor() {
        assertThatThrownBy(() -> ConnectionAttributes.Key.of("   ", String.class))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must not be blank")
                .hasMessageContaining("diagnostic");
    }

    @Test
    void anEmptyKeyNameIsRefused() {
        assertThatThrownBy(() -> ConnectionAttributes.Key.of("", String.class))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must not be blank");
    }

    @Test
    void aNullKeyNameIsRefused() {
        assertThatThrownBy(() -> ConnectionAttributes.Key.of(null, String.class))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("name");
    }

    @Test
    void aNullKeyTypeIsRefused() {
        assertThatThrownBy(() -> ConnectionAttributes.Key.of("account", null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("type");
    }

    @Test
    void aKeyReportsTheTypeItWasBuiltWith() {
        assertThat(ACCOUNT.type()).isEqualTo(String.class);
        assertThat(VERSION.type()).isEqualTo(Integer.class);
    }

    @Test
    void settingAValueOfTheWrongTypeThroughARawKeyFailsAtTheStoreNamingTheKey() {
        final ConnectionAttributes attributes = new ConnectionAttributes();
        @SuppressWarnings({"unchecked", "rawtypes"})
        final ConnectionAttributes.Key<Object> rawAccount = (ConnectionAttributes.Key) ACCOUNT;

        assertThatThrownBy(() -> attributes.set(rawAccount, 5L))
                .as("a raw-typed key compiles past the type parameter, so the check has to happen "
                        + "here rather than at some later get()")
                .isInstanceOf(ClassCastException.class)
                .hasMessageContaining("account")
                .hasMessageContaining(String.class.getName())
                .hasMessageContaining(Long.class.getName());
        assertThat(attributes.contains(ACCOUNT))
                .as("a refused set must not have left the wrongly typed value behind")
                .isFalse();
    }

    @Test
    void aNullValueIsRefusedRatherThanStoredAsAnAbsentOne() {
        final ConnectionAttributes attributes = new ConnectionAttributes();

        assertThatThrownBy(() -> attributes.set(ACCOUNT, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("value");
        assertThat(attributes.contains(ACCOUNT))
                .as("a refused set must not have left the key half present")
                .isFalse();
    }

    @Test
    void aNullKeyIsRefusedByEveryAccessor() {
        final ConnectionAttributes attributes = new ConnectionAttributes();

        assertThatThrownBy(() -> attributes.get(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("key");
        assertThatThrownBy(() -> attributes.set(null, "value"))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("key");
        assertThatThrownBy(() -> attributes.remove(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("key");
        assertThatThrownBy(() -> attributes.contains(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("key");
    }

    @Test
    void aValueStoredUnderAKeyComesBackOutUnderThatKeyWithItsOwnType() {
        final ConnectionAttributes attributes = new ConnectionAttributes();

        attributes.set(ACCOUNT, "erik");
        attributes.set(VERSION, 7);

        final String account = attributes.get(ACCOUNT);
        final Integer version = attributes.get(VERSION);
        assertThat(account).isEqualTo("erik");
        assertThat(version).isEqualTo(7);
    }

    @Test
    void aKeyNothingWasStoredUnderAnswersNullRatherThanThrowing() {
        final ConnectionAttributes attributes = new ConnectionAttributes();

        assertThat(attributes.get(ACCOUNT)).isNull();
        assertThat(attributes.contains(ACCOUNT)).isFalse();
    }

    @Test
    void twoKeysWithTheSameNameDoNotSeeEachOthersValues() {
        final ConnectionAttributes.Key<String> mine = ConnectionAttributes.Key.of("session", String.class);
        final ConnectionAttributes.Key<String> theirs = ConnectionAttributes.Key.of("session", String.class);
        final ConnectionAttributes attributes = new ConnectionAttributes();

        attributes.set(mine, "ours");

        assertThat(attributes.get(theirs))
                .as("a key's identity is the instance, so a name two libraries both chose is not a "
                        + "collision")
                .isNull();
        assertThat(attributes.get(mine)).isEqualTo("ours");
    }

    @Test
    void settingAgainReplacesTheValueThatWasThere() {
        final ConnectionAttributes attributes = new ConnectionAttributes();

        attributes.set(ACCOUNT, "first");
        attributes.set(ACCOUNT, "second");

        assertThat(attributes.get(ACCOUNT)).isEqualTo("second");
    }

    @Test
    void removingReturnsTheValueThatWasThereAndLeavesNothingBehind() {
        final ConnectionAttributes attributes = new ConnectionAttributes();
        attributes.set(ACCOUNT, "erik");

        assertThat(attributes.remove(ACCOUNT)).isEqualTo("erik");
        assertThat(attributes.contains(ACCOUNT)).isFalse();
        assertThat(attributes.get(ACCOUNT)).isNull();
    }

    @Test
    void removingAKeyNothingWasStoredUnderAnswersNull() {
        assertThat(new ConnectionAttributes().remove(ACCOUNT)).isNull();
    }

    @Test
    void twoSetsOfAttributesHoldTheirValuesApart() {
        final ConnectionAttributes one = new ConnectionAttributes();
        final ConnectionAttributes other = new ConnectionAttributes();

        one.set(ACCOUNT, "erik");

        assertThat(other.get(ACCOUNT))
                .as("attributes belong to one connection, so nothing set on one is visible on "
                        + "another")
                .isNull();
    }

    @Test
    void theDescriptionCountsWhatIsSetWithoutNamingAnyOfIt() {
        final ConnectionAttributes attributes = new ConnectionAttributes();
        attributes.set(ACCOUNT, "a-session-token-nobody-should-log");

        assertThat(attributes.toString())
                .contains("1 set")
                .doesNotContain("a-session-token-nobody-should-log")
                .doesNotContain("account");
    }

    @Test
    void aKeyPrintsAsTheNameItWasGiven() {
        assertThat(ACCOUNT.name()).isEqualTo("account");
        assertThat(ACCOUNT).hasToString("account");
    }
}
