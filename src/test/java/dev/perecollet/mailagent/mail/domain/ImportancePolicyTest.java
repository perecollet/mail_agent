package dev.perecollet.mailagent.mail.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ImportancePolicyTest {

    private final ImportancePolicy policy = new ImportancePolicy();

    /** Every inbound combination of the four signals. */
    @ParameterizedTest(name = "provider={0} unsubscribe={1} direct={2} known={3} -> {4}")
    @CsvSource({
        "false, false, false, false, false",
        "false, false, false, true,  false",
        "false, false, true,  false, false",
        "false, false, true,  true,  true",
        "false, true,  false, false, false",
        "false, true,  false, true,  false",
        "false, true,  true,  false, false",
        "false, true,  true,  true,  true",
        "true,  false, false, false, true",
        "true,  false, false, true,  true",
        "true,  false, true,  false, true",
        "true,  false, true,  true,  true",
        "true,  true,  false, false, false",
        "true,  true,  false, true,  true",
        "true,  true,  true,  false, false",
        "true,  true,  true,  true,  true"
    })
    void inboundTruthTable(boolean providerImportant, boolean hasListUnsubscribe, boolean directRecipient,
            boolean knownCorrespondent, boolean expected) {
        ImportanceSignals signals = new ImportanceSignals(
                false, providerImportant, hasListUnsubscribe, directRecipient, knownCorrespondent);

        assertThat(policy.isImportant(signals)).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({
        "false, false, false, false",
        "true,  false, false, false",
        "false, true,  false, false",
        "false, false, true,  false",
        "false, false, false, true",
        "true,  true,  true,  true"
    })
    void outboundIsNeverImportant(boolean providerImportant, boolean hasListUnsubscribe, boolean directRecipient,
            boolean knownCorrespondent) {
        ImportanceSignals signals = new ImportanceSignals(
                true, providerImportant, hasListUnsubscribe, directRecipient, knownCorrespondent);

        assertThat(policy.isImportant(signals)).isFalse();
    }

    @Test
    void rejectsNullSignals() {
        assertThatThrownBy(() -> policy.isImportant(null)).isInstanceOf(NullPointerException.class);
    }
}
