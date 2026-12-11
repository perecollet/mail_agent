package dev.perecollet.mailagent.agent.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.perecollet.mailagent.agent.application.port.out.ConversationRepository;
import dev.perecollet.mailagent.agent.domain.Conversation;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ConversationResetServiceTest {

    private static final long CHAT = 1001L;
    private static final Instant STARTED = Instant.parse("2026-03-01T08:00:00Z");
    private static final Instant NOW = Instant.parse("2026-03-01T09:30:00Z");

    private final ConversationRepository conversations = mock(ConversationRepository.class);
    private final ConversationResetService service =
            new ConversationResetService(conversations, Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void closesTheOpenConversationNow() {
        when(conversations.findOpen(CHAT)).thenReturn(Optional.of(new Conversation(7, CHAT, STARTED, null)));

        boolean reset = service.reset(CHAT);

        assertThat(reset).isTrue();
        verify(conversations).close(new Conversation(7, CHAT, STARTED, NOW));
    }

    @Test
    void reportsWhenThereWasNoOpenConversation() {
        when(conversations.findOpen(CHAT)).thenReturn(Optional.empty());

        boolean reset = service.reset(CHAT);

        assertThat(reset).isFalse();
        verify(conversations, never()).close(any());
    }
}
