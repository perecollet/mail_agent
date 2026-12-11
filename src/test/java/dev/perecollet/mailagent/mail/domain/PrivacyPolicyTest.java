package dev.perecollet.mailagent.mail.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class PrivacyPolicyTest {

    private final PrivacyPolicy policy = new PrivacyPolicy(
            List.of("bank.example", "@Health.Example", "*.insurer.example", "clinic.example.", "  ", ""),
            List.of(" Lawyer@Firm.Example "));

    @ParameterizedTest
    @CsvSource({
            "alerts@bank.example,          true",
            "ALERTS@BANK.EXAMPLE,          true",
            "  alerts@bank.example  ,      true",
            "no-reply@mail.bank.example,   true",
            "a@deep.sub.bank.example,      true",
            "a@bank.example.,              true",
            "a@health.example,             true",
            "a@insurer.example,            true",
            "a@portal.insurer.example,     true",
            "a@clinic.example,             true",
            "lawyer@firm.example,          true",
            "other@firm.example,           false",
            "a@notbank.example,            false",
            "a@bank.example.org,           false",
            "a@example,                    false",
            "bank.example,                 false",
    })
    void matchesAddressesAndDomainsWithTheirSubdomains(String address, boolean expected) {
        assertThat(policy.isProtected(address)).isEqualTo(expected);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   "})
    void nullOrBlankIsNotProtected(String address) {
        assertThat(policy.isProtected(address)).isFalse();
    }

    @Test
    void anEmptyPolicyProtectsNothing() {
        PrivacyPolicy empty = new PrivacyPolicy(null, Arrays.asList("", null));

        assertThat(empty.isProtected("a@bank.example")).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"@", "*.", ".", "@.", " * . "})
    void entriesThatNormalizeToNothingProtectNothing(String entry) {
        PrivacyPolicy blank = new PrivacyPolicy(List.of(entry), List.of());

        assertThat(blank.isProtected("a@bank.example")).isFalse();
        assertThat(blank.isProtected("a@example")).isFalse();
    }

    @Test
    void anOutboundEmailIsNotProtectedByItsOwnSender() {
        Participants participants = new Participants(
                "alerts@bank.example", List.of("friend@example.org"), List.of(), true);

        assertThat(policy.isProtected(participants)).isFalse();
    }

    @Test
    void aProtectedToRecipientDoesNotProtectAnInboundEmail() {
        assertThat(policy.isProtected(
                inbound("friend@example.org", List.of("alerts@bank.example"), List.of()))).isFalse();
    }

    @Test
    void anInboundEmailIsProtectedByItsSender() {
        assertThat(policy.isProtected(inbound("alerts@bank.example", List.of("me@example.org"), List.of())))
                .isTrue();
    }

    @Test
    void aProtectedRecipientDoesNotProtectAnInboundEmail() {
        assertThat(policy.isProtected(
                inbound("friend@example.org", List.of("me@example.org"), List.of("lawyer@firm.example"))))
                .isFalse();
    }

    @Test
    void anInboundEmailWithoutSenderIsNotProtected() {
        assertThat(policy.isProtected(inbound(null, List.of("alerts@bank.example"), null))).isFalse();
    }

    @Test
    void anOutboundEmailIsProtectedByAnyToRecipient() {
        assertThat(policy.isProtected(
                outbound(List.of("friend@example.org", "support@bank.example"), List.of())))
                .isTrue();
    }

    @Test
    void anOutboundEmailIsProtectedByAnyCcRecipient() {
        assertThat(policy.isProtected(outbound(List.of("friend@example.org"), List.of("lawyer@firm.example"))))
                .isTrue();
    }

    @Test
    void anOutboundEmailWithoutProtectedRecipientsIsNotProtected() {
        assertThat(policy.isProtected(outbound(List.of("friend@example.org"), null))).isFalse();
    }

    @Test
    void participantsToleratesNullListsAndNullEntries() {
        Participants participants = new Participants(null, null, Arrays.asList("a@example.org", null), false);

        assertThat(participants.to()).isEmpty();
        assertThat(participants.cc()).containsExactly("a@example.org");
    }

    @Test
    void toStringShowsCountsOnly() {
        assertThat(policy.toString())
                .isEqualTo("PrivacyPolicy[excludedDomains=4, excludedAddresses=1]")
                .doesNotContain("bank");
    }

    private static Participants inbound(String from, List<String> to, List<String> cc) {
        return new Participants(from, to, cc, false);
    }

    private static Participants outbound(List<String> to, List<String> cc) {
        return new Participants("me@example.org", to, cc, true);
    }

    @ParameterizedTest
    @ValueSource(strings = {"someone@bank.example", "@@bank.example", "a@"})
    void aDomainEntryWithAnAtSignFailsWithoutEchoingIt(String entry) {
        assertThatThrownBy(() -> new PrivacyPolicy(List.of("health.example", entry), List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("excluded-domains")
                .hasMessageNotContaining(entry.strip());
    }

    @ParameterizedTest
    @ValueSource(strings = {"lawyer.example", "someone"})
    void anAddressEntryWithoutAnAtSignFailsWithoutEchoingIt(String entry) {
        assertThatThrownBy(() -> new PrivacyPolicy(List.of(), List.of("a@firm.example", entry)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("excluded-addresses")
                .hasMessageNotContaining(entry);
    }

    @Test
    void exposesTheNormalizedListsForSqlEvaluation() {
        PrivacyPolicy policy = new PrivacyPolicy(List.of(" @Bank.Example. ", "*.health.example"),
                List.of(" Lawyer@Firm.Example "));

        assertThat(policy.excludedDomains()).containsExactlyInAnyOrder("bank.example", "health.example");
        assertThat(policy.excludedAddresses()).containsExactly("lawyer@firm.example");
        assertThat(policy.isEmpty()).isFalse();
        assertThat(new PrivacyPolicy(List.of(" "), null).isEmpty()).isTrue();
    }
}
