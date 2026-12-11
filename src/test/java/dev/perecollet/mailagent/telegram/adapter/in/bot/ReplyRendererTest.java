package dev.perecollet.mailagent.telegram.adapter.in.bot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.perecollet.mailagent.agent.domain.AgentReply;
import dev.perecollet.mailagent.agent.domain.ReplyReferences.Kind;
import dev.perecollet.mailagent.agent.domain.ReplyReferences.Reference;
import dev.perecollet.mailagent.agent.domain.RunStatus;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;

class ReplyRendererTest {

    private static final long CHAT = 42L;

    private final ReplyRenderer renderer = new ReplyRenderer();

    @Test
    void rendersAnAnswerAsPlainTextWithoutLinkPreviews() {
        AgentReply reply = new AgentReply(RunStatus.COMPLETED, "See https://example.com [1]",
                List.of(new Reference(1, Kind.MAIL, 812)));

        List<SendMessage> messages = renderer.render(CHAT, reply);

        assertThat(messages).singleElement().satisfies(message -> {
            assertThat(message.getChatId()).isEqualTo("42");
            assertThat(message.getText()).isEqualTo("See https://example.com [1]");
            assertThat(message.getParseMode()).isNull();
            assertPreviewDisabled(message);
        });
    }

    @Test
    void turnsEachReferenceIntoAButtonWithItsCallbackData() {
        AgentReply reply = new AgentReply(RunStatus.COMPLETED, "Invoice [1], PDF [2], reply [3]", List.of(
                new Reference(1, Kind.MAIL, 812),
                new Reference(2, Kind.ATTACHMENT, 3301),
                new Reference(3, Kind.MAIL, 900)));

        InlineKeyboardMarkup markup = (InlineKeyboardMarkup) renderer.render(CHAT, reply).getFirst().getReplyMarkup();

        assertThat(markup.getKeyboard()).hasSize(2);
        assertThat(markup.getKeyboard().get(0)).extracting(InlineKeyboardButton::getText)
                .containsExactly("[1] Ver correo", "[2] Descargar adjunto");
        assertThat(markup.getKeyboard().get(0)).extracting(InlineKeyboardButton::getCallbackData)
                .containsExactly("m:812", "a:3301");
        assertThat(markup.getKeyboard().get(1)).extracting(InlineKeyboardButton::getCallbackData)
                .containsExactly("m:900");
        markup.getKeyboard().stream().flatMap(List::stream)
                .forEach(button -> assertThat(button.getUrl()).isNull());
    }

    @Test
    void sendsNoKeyboardWithoutReferences() {
        AgentReply reply = new AgentReply(RunStatus.COMPLETED, "Nothing found.", List.of());

        assertThat(renderer.render(CHAT, reply).getFirst().getReplyMarkup()).isNull();
    }

    @Test
    void capsTheButtonsAtTelegramsLimit() {
        List<Reference> references = IntStream.rangeClosed(1, 120)
                .mapToObj(n -> new Reference(n, Kind.MAIL, n)).toList();
        AgentReply reply = new AgentReply(RunStatus.COMPLETED, "Many", references);

        InlineKeyboardMarkup markup = (InlineKeyboardMarkup) renderer.render(CHAT, reply).getFirst().getReplyMarkup();

        assertThat(markup.getKeyboard().stream().mapToInt(List::size).sum()).isEqualTo(ReplyRenderer.MAX_BUTTONS);
    }

    @Test
    void marksAnAnswerCutByTheIterationCap() {
        AgentReply reply = new AgentReply(RunStatus.MAX_ITERATIONS, "Partial answer", List.of());

        assertThat(renderer.render(CHAT, reply).getFirst().getText())
                .startsWith("Partial answer")
                .endsWith(ReplyRenderer.MAX_ITERATIONS_NOTE);
    }

    @Test
    void wordsABudgetRefusalItself() {
        SendMessage message = renderer.render(CHAT, AgentReply.budgetExceeded()).getFirst();

        assertThat(message.getText()).isEqualTo(ReplyRenderer.BUDGET_EXCEEDED);
        assertThat(message.getReplyMarkup()).isNull();
        assertPreviewDisabled(message);
    }

    @Test
    void wordsAFailureItself() {
        SendMessage message = renderer.render(CHAT, AgentReply.failed()).getFirst();

        assertThat(message.getText()).isEqualTo(ReplyRenderer.FAILED);
        assertPreviewDisabled(message);
    }

    @Test
    void splitsALongAnswerAtLineBreaksAndPutsTheButtonsOnTheLastMessage() {
        String paragraph = "x".repeat(3000);
        String text = paragraph + "\n" + paragraph + "\n" + "end [1]";
        AgentReply reply = new AgentReply(RunStatus.COMPLETED, text, List.of(new Reference(1, Kind.MAIL, 7)));

        List<SendMessage> messages = renderer.render(CHAT, reply);

        assertThat(messages).hasSize(2);
        assertThat(messages).allSatisfy(message -> {
            assertThat(message.getText().length()).isLessThanOrEqualTo(ReplyRenderer.MAX_MESSAGE_LENGTH);
            assertPreviewDisabled(message);
        });
        assertThat(messages.get(0).getText()).isEqualTo(paragraph);
        assertThat(messages.get(0).getReplyMarkup()).isNull();
        assertThat(messages.get(1).getText()).isEqualTo(paragraph + "\nend [1]");
        assertThat(messages.get(1).getReplyMarkup()).isNotNull();
    }

    @Test
    void splitsTextWithoutBreaksAtTheLimitWithoutCuttingASurrogatePair() {
        String text = "a".repeat(ReplyRenderer.MAX_MESSAGE_LENGTH - 1) + "😀" + "b".repeat(10);

        List<String> chunks = ReplyRenderer.split(text);

        assertThat(chunks).hasSize(2);
        assertThat(chunks.get(0)).hasSize(ReplyRenderer.MAX_MESSAGE_LENGTH - 1);
        assertThat(chunks.get(1)).startsWith("😀");
        assertThat(String.join("", chunks)).isEqualTo(text);
    }

    @Test
    void plainMessagesHaveNoPreviewAndNoParseMode() {
        SendMessage message = renderer.plain(CHAT, "Hola");

        assertThat(message.getParseMode()).isNull();
        assertThat(message.getReplyMarkup()).isNull();
        assertPreviewDisabled(message);
    }

    @Test
    void rejectsABlankPlainMessage() {
        assertThatThrownBy(() -> renderer.plain(CHAT, " ")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void textSplitsALongNoticeIntoPlainMessagesWithoutButtons() {
        String text = ("line\n").repeat(2000);

        List<SendMessage> messages = renderer.text(CHAT, text);

        assertThat(messages).hasSizeGreaterThan(1).allSatisfy(message -> {
            assertThat(message.getText()).hasSizeLessThanOrEqualTo(ReplyRenderer.MAX_MESSAGE_LENGTH);
            assertThat(message.getParseMode()).isNull();
            assertThat(message.getReplyMarkup()).isNull();
            assertPreviewDisabled(message);
        });
    }

    @Test
    void rejectsABlankText() {
        assertThatThrownBy(() -> renderer.text(CHAT, " ")).isInstanceOf(IllegalArgumentException.class);
    }

    static void assertPreviewDisabled(SendMessage message) {
        assertThat(message.getLinkPreviewOptions()).isNotNull();
        assertThat(message.getLinkPreviewOptions().getIsDisabled()).isTrue();
    }
}
