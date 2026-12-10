package dev.perecollet.mailagent.sync.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class OwnAddressesTest {

    private final OwnAddresses own = new OwnAddresses(List.of("owner@mail.example", "owner@other.example"));

    @ParameterizedTest
    @ValueSource(strings = {
            "owner@mail.example", "Owner@Mail.Example", "  owner@other.example  ", "OWNER@OTHER.EXAMPLE"})
    void recognizesOwnAddressesRegardlessOfCaseAndSpaces(String address) {
        assertThat(own.contains(address)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"someone@mail.example", "owner@mail.example.invalid", "wner@mail.example", "owner", ""})
    void rejectsAddressesThatAreNotOwn(String address) {
        assertThat(own.contains(address)).isFalse();
    }

    @Test
    void nullIsNotOwn() {
        assertThat(own.contains(null)).isFalse();
    }

    @Test
    void normalizesTheConfiguredAddressesToo() {
        OwnAddresses configuredInUpperCase = new OwnAddresses(List.of("  Owner@Mail.EXAMPLE "));

        assertThat(configuredInUpperCase.contains("owner@mail.example")).isTrue();
    }

    @Test
    void ignoresBlankConfiguredAddresses() {
        OwnAddresses withBlank = new OwnAddresses(List.of("owner@mail.example", "   "));

        assertThat(withBlank.contains("")).isFalse();
        assertThat(withBlank.contains("   ")).isFalse();
    }

    @Test
    void isNotAffectedByLaterChangesToTheSourceList() {
        List<String> source = new ArrayList<>(List.of("owner@mail.example"));
        OwnAddresses copy = new OwnAddresses(source);

        source.add("intruder@elsewhere.invalid");

        assertThat(copy.contains("intruder@elsewhere.invalid")).isFalse();
    }

    @Test
    void doesNotPrintTheAddresses() {
        assertThat(own.toString()).doesNotContain("owner").contains("count=2");
    }
}
