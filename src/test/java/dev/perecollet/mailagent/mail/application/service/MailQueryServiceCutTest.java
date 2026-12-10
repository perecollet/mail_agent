package dev.perecollet.mailagent.mail.application.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class MailQueryServiceCutTest {

    @Test
    void shortTextAndNullAreReturnedAsIs() {
        assertThat(MailQueryService.cut(null, 5)).isNull();
        assertThat(MailQueryService.cut("abc", 5)).isEqualTo("abc");
        assertThat(MailQueryService.cut("abcde", 5)).isEqualTo("abcde");
    }

    @Test
    void longTextIsCutToTheLimit() {
        assertThat(MailQueryService.cut("abcdefgh", 5)).isEqualTo("abcde");
    }

    @Test
    void aSurrogatePairIsNeverSplit() {
        String smiley = "😀";

        assertThat(MailQueryService.cut("abcd" + smiley + "ef", 5)).isEqualTo("abcd");
        assertThat(MailQueryService.cut("abc" + smiley + "ef", 5)).isEqualTo("abc" + smiley);
    }
}
