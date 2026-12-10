package dev.perecollet.mailagent.telegram.adapter.in.bot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Set;
import org.junit.jupiter.api.Test;

class TelegramBotSettingsTest {

    @Test
    void neverPrintsTheToken() {
        var settings = new TelegramBotSettings("123:secret-token", Set.of(1001L));

        assertThat(settings.toString()).doesNotContain("secret-token").contains("botToken=***");
    }

    @Test
    void requiresATokenAndAnAllowlist() {
        Set<Long> allowed = Set.of(1001L);
        Set<Long> none = Set.of();

        assertThatThrownBy(() -> new TelegramBotSettings(" ", allowed)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TelegramBotSettings("123:t", none)).isInstanceOf(IllegalArgumentException.class);
    }
}
