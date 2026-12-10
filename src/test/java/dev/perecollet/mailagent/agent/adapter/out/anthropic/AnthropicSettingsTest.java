package dev.perecollet.mailagent.agent.adapter.out.anthropic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class AnthropicSettingsTest {

    @Test
    void toStringNeverPrintsTheApiKey() {
        var settings = new AnthropicSettings("sk-ant-test-secret", AnthropicSettings.DEFAULT_BASE_URL,
                Duration.ofSeconds(60), 2);

        assertThat(settings.toString()).doesNotContain("sk-ant-test-secret").contains("apiKey=***");
    }

    @Test
    void validatesSettings() {
        var url = AnthropicSettings.DEFAULT_BASE_URL;
        assertThatThrownBy(() -> new AnthropicSettings(" ", url, Duration.ofSeconds(1), 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AnthropicSettings("k", url, Duration.ZERO, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AnthropicSettings("k", url, Duration.ofSeconds(1), -1))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
