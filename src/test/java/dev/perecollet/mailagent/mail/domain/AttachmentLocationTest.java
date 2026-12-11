package dev.perecollet.mailagent.mail.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AttachmentLocationTest {

    private static AttachmentLocation at(String partPath) {
        return new AttachmentLocation(1, "main", "INBOX", 7, 42, partPath, null, "application/pdf", null);
    }

    @ParameterizedTest
    @ValueSource(strings = {"1", "2", "2.1", "10.3.12"})
    void acceptsImapPartPaths(String path) {
        assertThat(at(path).partPath()).isEqualTo(path);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "0", "2.", ".1", "2..1", "1.0", "p1", "1 ", "1.TEXT"})
    void rejectsAnythingElseAsPartPath(String path) {
        assertThatThrownBy(() -> at(path)).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(longs = {0, -1})
    void rejectsANonPositiveUid(long uid) {
        assertThatThrownBy(() -> new AttachmentLocation(1, "main", "INBOX", 7, uid, "1", null, "text/plain", null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(longs = {-1})
    void rejectsANegativeSize(long size) {
        assertThatThrownBy(() -> new AttachmentLocation(1, "main", "INBOX", 7, 1, "1", null, "text/plain", size))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
