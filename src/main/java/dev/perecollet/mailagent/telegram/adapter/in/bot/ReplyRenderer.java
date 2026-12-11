package dev.perecollet.mailagent.telegram.adapter.in.bot;

import dev.perecollet.mailagent.agent.domain.AgentReply;
import dev.perecollet.mailagent.agent.domain.ReplyReferences.Kind;
import dev.perecollet.mailagent.agent.domain.ReplyReferences.Reference;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.LinkPreviewOptions;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardRow;

/**
 * Turns an {@link AgentReply} into Telegram messages (design §9).
 *
 * <p>Every message is plain text (no parse mode, so nothing in an email can inject formatting or hidden links) and
 * has link previews disabled, which closes the exfiltration channel of previews. A text longer than Telegram's limit
 * is split into several messages, preferably at line breaks. Each reference of the reply becomes an inline button on
 * the last message: {@code m:<id>} to view an email and {@code a:<id>} to download an attachment; they are handled
 * by the callback handler (#37).
 */
public class ReplyRenderer {

    /** Telegram's limit for the text of one message. */
    static final int MAX_MESSAGE_LENGTH = 4096;

    /** Telegram's limit for the buttons of one inline keyboard. */
    static final int MAX_BUTTONS = 100;

    static final int BUTTONS_PER_ROW = 2;

    static final String BUDGET_EXCEEDED =
            "Se ha alcanzado el presupuesto diario de la API. Vuelve a preguntar mañana.";
    static final String FAILED = "No he podido responder ahora mismo. Inténtalo de nuevo en un rato.";
    static final String MAX_ITERATIONS_NOTE =
            "(Respuesta parcial: he llegado al límite de búsquedas para esta pregunta.)";

    private static final LinkPreviewOptions NO_PREVIEW = LinkPreviewOptions.builder().isDisabled(true).build();

    /** The messages that answer {@code reply} in {@code chatId}, in sending order; never empty. */
    public List<SendMessage> render(long chatId, AgentReply reply) {
        Objects.requireNonNull(reply, "reply");
        String text = switch (reply.status()) {
            case COMPLETED -> reply.text();
            case MAX_ITERATIONS -> reply.text() + "\n\n" + MAX_ITERATIONS_NOTE;
            case BUDGET_EXCEEDED -> BUDGET_EXCEEDED;
            case FAILED, RUNNING -> FAILED;
        };
        // AgentReply guarantees that only an answer carries references; RUNNING never reaches here.
        return render(chatId, text, reply.references());
    }

    /**
     * The messages that show {@code text} in {@code chatId}, split as needed, with one button per reference on the
     * last message; never empty. Used for the bot's own content, such as an email opened with "view email".
     */
    public List<SendMessage> render(long chatId, String text, List<Reference> references) {
        Objects.requireNonNull(text, "text");
        List<String> chunks = split(text);
        if (chunks.isEmpty()) {
            throw new IllegalArgumentException("text must not be blank");
        }
        InlineKeyboardMarkup buttons = buttons(references);
        List<SendMessage> messages = new ArrayList<>(chunks.size());
        for (int i = 0; i < chunks.size(); i++) {
            boolean last = i == chunks.size() - 1;
            messages.add(message(chatId, chunks.get(i), last ? buttons : null));
        }
        return List.copyOf(messages);
    }

    /** A plain-text message without buttons, e.g. a notice of the bot itself. */
    public SendMessage plain(long chatId, String text) {
        Objects.requireNonNull(text, "text");
        if (text.isBlank() || text.length() > MAX_MESSAGE_LENGTH) {
            throw new IllegalArgumentException("text must be non-blank and fit in one message");
        }
        return message(chatId, text, null);
    }

    /** A plain-text notice of the bot itself, without buttons, split into several messages if it is too long. */
    public List<SendMessage> text(long chatId, String text) {
        Objects.requireNonNull(text, "text");
        if (text.isBlank()) {
            throw new IllegalArgumentException("text must not be blank");
        }
        return split(text).stream().map(chunk -> message(chatId, chunk, null)).toList();
    }

    private static SendMessage message(long chatId, String text, InlineKeyboardMarkup buttons) {
        // No parseMode: Telegram shows the text as is.
        return SendMessage.builder()
                .chatId(chatId)
                .text(text)
                .linkPreviewOptions(NO_PREVIEW)
                .replyMarkup(buttons)
                .build();
    }

    private static InlineKeyboardMarkup buttons(List<Reference> references) {
        if (references.isEmpty()) {
            return null;
        }
        List<InlineKeyboardRow> rows = new ArrayList<>();
        InlineKeyboardRow row = new InlineKeyboardRow();
        for (Reference reference : references.subList(0, Math.min(references.size(), MAX_BUTTONS))) {
            row.add(button(reference));
            if (row.size() == BUTTONS_PER_ROW) {
                rows.add(row);
                row = new InlineKeyboardRow();
            }
        }
        if (!row.isEmpty()) {
            rows.add(row);
        }
        return InlineKeyboardMarkup.builder().keyboard(rows).build();
    }

    private static InlineKeyboardButton button(Reference reference) {
        String label = reference.kind() == Kind.MAIL ? "Ver correo" : "Descargar adjunto";
        String prefix = reference.kind() == Kind.MAIL ? "m:" : "a:";
        return InlineKeyboardButton.builder()
                .text("[" + reference.number() + "] " + label)
                .callbackData(prefix + reference.id())
                .build();
    }

    /** Splits {@code text} into chunks of at most {@link #MAX_MESSAGE_LENGTH}, at a line break when possible. */
    static List<String> split(String text) {
        List<String> chunks = new ArrayList<>();
        String rest = text.strip();
        while (rest.length() > MAX_MESSAGE_LENGTH) {
            int cut = rest.lastIndexOf('\n', MAX_MESSAGE_LENGTH);
            if (cut < MAX_MESSAGE_LENGTH / 2) {
                cut = rest.lastIndexOf(' ', MAX_MESSAGE_LENGTH);
            }
            if (cut < MAX_MESSAGE_LENGTH / 2) {
                cut = MAX_MESSAGE_LENGTH;
                if (Character.isHighSurrogate(rest.charAt(cut - 1))) {
                    cut--;
                }
            }
            String chunk = rest.substring(0, cut).strip();
            if (!chunk.isEmpty()) {
                chunks.add(chunk);
            }
            rest = rest.substring(cut).strip();
        }
        if (!rest.isEmpty()) {
            chunks.add(rest);
        }
        return chunks;
    }
}
