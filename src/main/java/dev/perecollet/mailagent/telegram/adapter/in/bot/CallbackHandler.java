package dev.perecollet.mailagent.telegram.adapter.in.bot;

import dev.perecollet.mailagent.agent.domain.ReplyReferences.Kind;
import dev.perecollet.mailagent.agent.domain.ReplyReferences.Reference;
import dev.perecollet.mailagent.mail.application.port.in.LocateAttachment;
import dev.perecollet.mailagent.mail.application.port.in.ViewEmail;
import dev.perecollet.mailagent.mail.domain.AttachmentLocation;
import dev.perecollet.mailagent.mail.domain.AttachmentRef;
import dev.perecollet.mailagent.mail.domain.EmailDetail;
import dev.perecollet.mailagent.telegram.application.port.out.AttachmentDownloader;
import dev.perecollet.mailagent.telegram.application.port.out.AttachmentDownloader.Downloaded;
import dev.perecollet.mailagent.telegram.application.port.out.AttachmentDownloader.Gone;
import dev.perecollet.mailagent.telegram.application.port.out.AttachmentDownloader.Result;
import dev.perecollet.mailagent.telegram.application.port.out.AttachmentDownloader.Source;
import dev.perecollet.mailagent.telegram.application.port.out.AttachmentDownloader.TooLarge;
import dev.perecollet.mailagent.telegram.application.port.out.TelegramMetrics.UpdateResult;
import java.io.ByteArrayInputStream;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.send.SendDocument;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.InputFile;
import org.telegram.telegrambots.meta.api.objects.message.Message;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import org.telegram.telegrambots.meta.generics.TelegramClient;

/**
 * The inline buttons of the bot's replies (design §9): {@code m:<id>} shows an email and {@code a:<id>} sends an
 * attachment. Neither goes through the model: the email is read from Postgres, the attachment is downloaded from
 * the mail server read-only and sent with {@code sendDocument}.
 *
 * <p>Only presses from an allowlisted private chat are handled, and only for a button that is on the pressed message
 * itself. The bot only puts buttons for ids a tool returned in the same run ({@code ReplyReferences}) or for the
 * attachments of an email it showed, so a forged {@code callback_data} with any other id is refused. Logs carry ids
 * and exception types only, never email content.
 */
public class CallbackHandler {

    private static final Logger log = LoggerFactory.getLogger(CallbackHandler.class);

    /** Telegram's limit for files a bot sends. */
    static final int MAX_DOCUMENT_BYTES = 50 * 1024 * 1024;

    /** IMAP reports the encoded size: base64 is about 4/3 of the decoded one, so 3/2 is a safe upper bound. */
    static final long MAX_ENCODED_BYTES = MAX_DOCUMENT_BYTES * 3L / 2;

    static final String INVALID_BUTTON = "Ese botón no es válido.";
    static final String EXPIRED_BUTTON = "Ese botón ya no está disponible. Vuelve a preguntar.";
    static final String EMAIL_UNAVAILABLE = "Ese correo ya no está disponible.";
    static final String ATTACHMENT_UNAVAILABLE = "Ese adjunto ya no está disponible.";
    static final String ATTACHMENT_GONE = "Ese adjunto ya no está en el servidor de correo.";
    static final String ATTACHMENT_TOO_LARGE = "El adjunto supera los 50 MB que permite Telegram.";
    static final String DOWNLOAD_FAILED = "No he podido descargar el adjunto ahora mismo. Inténtalo más tarde.";
    static final String VIEW_FAILED = "No he podido abrir el correo ahora mismo. Inténtalo más tarde.";
    static final String DEFAULT_FILE_NAME = "adjunto";
    static final int MAX_FILE_NAME_LENGTH = 200;

    private static final Pattern DATA = Pattern.compile("([ma]):([1-9][0-9]{0,17})");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm", Locale.ROOT);

    private final ViewEmail viewEmail;
    private final LocateAttachment locateAttachment;
    private final AttachmentDownloader downloader;
    private final TelegramClient telegram;
    private final ReplyRenderer renderer;
    private final Set<Long> allowedChatIds;

    public CallbackHandler(ViewEmail viewEmail, LocateAttachment locateAttachment, AttachmentDownloader downloader,
            TelegramClient telegram, ReplyRenderer renderer, Set<Long> allowedChatIds) {
        this.viewEmail = Objects.requireNonNull(viewEmail, "viewEmail");
        this.locateAttachment = Objects.requireNonNull(locateAttachment, "locateAttachment");
        this.downloader = Objects.requireNonNull(downloader, "downloader");
        this.telegram = Objects.requireNonNull(telegram, "telegram");
        this.renderer = Objects.requireNonNull(renderer, "renderer");
        this.allowedChatIds = Set.copyOf(allowedChatIds);
        if (this.allowedChatIds.isEmpty()) {
            throw new IllegalArgumentException("at least one allowed chat id is required");
        }
    }

    /**
     * Handles one button press; never throws for a Telegram failure. Returns how it ended, for the bot's metrics:
     * a user outside the allowlist is {@code REJECTED_ALLOWLIST}, a press that cannot be checked or was not offered
     * is {@code IGNORED}, a failure to show the email or send the attachment is {@code ERROR}.
     */
    public UpdateResult handle(CallbackQuery query) {
        long userId = query.getFrom().getId();
        if (!allowedChatIds.contains(userId)) {
            log.info("Ignored button press from user {}: not in the allowlist", userId);
            return UpdateResult.REJECTED_ALLOWLIST;
        }
        if (!(query.getMessage() instanceof Message message)) {
            // no message (inline mode) or one the bot can no longer read: its buttons cannot be checked
            answer(query, EXPIRED_BUTTON);
            return UpdateResult.IGNORED;
        }
        long chatId = message.getChatId();
        if (chatId != userId || !Boolean.TRUE.equals(message.getChat().isUserChat())) {
            log.info("Ignored button press from user {}: not in its private chat", userId);
            answer(query, INVALID_BUTTON);
            return UpdateResult.IGNORED;
        }
        String data = query.getData();
        Matcher matcher = data == null ? null : DATA.matcher(data);
        if (matcher == null || !matcher.matches() || !isOnMessage(message, data)) {
            log.warn("Refused button press in chat {}: data not offered by the message", chatId);
            answer(query, INVALID_BUTTON);
            return UpdateResult.IGNORED;
        }
        answer(query, null);
        long id = Long.parseLong(matcher.group(2));
        boolean view = matcher.group(1).equals("m");
        try {
            if (view) {
                showEmail(chatId, id);
            } else {
                sendAttachment(chatId, id);
            }
        } catch (RuntimeException e) {
            // e.g. the database is down; the button was already answered, so the user hears back here
            log.error("Button {}:{} failed: {}", matcher.group(1), id, e.getClass().getSimpleName());
            send(renderer.plain(chatId, view ? VIEW_FAILED : DOWNLOAD_FAILED));
            return UpdateResult.ERROR;
        }
        return UpdateResult.HANDLED;
    }

    /** Whether one of the message's own inline buttons carries {@code data}: Telegram reports the sent keyboard. */
    private static boolean isOnMessage(Message message, String data) {
        InlineKeyboardMarkup markup = message.getReplyMarkup();
        if (markup == null || markup.getKeyboard() == null) {
            return false;
        }
        return markup.getKeyboard().stream()
                .filter(Objects::nonNull)
                .flatMap(List::stream)
                .filter(Objects::nonNull)
                .map(InlineKeyboardButton::getCallbackData)
                .anyMatch(data::equals);
    }

    private void showEmail(long chatId, long emailId) {
        Optional<EmailDetail> email = viewEmail.view(emailId);
        if (email.isEmpty()) {
            send(renderer.plain(chatId, EMAIL_UNAVAILABLE));
            return;
        }
        List<Reference> buttons = new ArrayList<>();
        String text = format(email.get(), buttons);
        renderer.render(chatId, text, buttons).forEach(this::send);
    }

    /** The email as plain text; adds one reference per attachment to {@code buttons}, numbered as listed. */
    static String format(EmailDetail email, List<Reference> buttons) {
        StringBuilder text = new StringBuilder();
        line(text, "De", email.sender());
        line(text, "Para", String.join(", ", email.to()));
        line(text, "CC", String.join(", ", email.cc()));
        line(text, "Fecha", DATE.format(email.date()));
        line(text, "Asunto", email.subject());
        line(text, "Cuenta", email.account());
        String body = email.bodyStripped();
        text.append('\n').append(body == null || body.isBlank() ? "(sin texto)" : body.strip()).append('\n');
        if (email.bodyTruncated()) {
            text.append("(texto recortado)\n");
        }
        if (!email.attachments().isEmpty()) {
            text.append("\nAdjuntos:\n");
            // one button each, within Telegram's keyboard limit; the rest are only counted
            int shown = Math.min(email.attachments().size(), ReplyRenderer.MAX_BUTTONS);
            for (AttachmentRef attachment : email.attachments().subList(0, shown)) {
                int number = buttons.size() + 1;
                buttons.add(new Reference(number, Kind.ATTACHMENT, attachment.id()));
                // sanitized like the sent file: a crafted name cannot add lines to the list
                text.append('[').append(number).append("] ").append(fileName(attachment.filename()))
                        .append(" (").append(size(attachment.sizeBytes())).append(")\n");
            }
            if (email.attachments().size() > shown) {
                text.append("(y ").append(email.attachments().size() - shown).append(" adjuntos más)\n");
            }
        }
        return text.toString();
    }

    private static void line(StringBuilder text, String label, String value) {
        if (value != null && !value.isBlank()) {
            text.append(label).append(": ").append(value.strip()).append('\n');
        }
    }

    private static String size(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        if (bytes < 1024 * 1024) {
            return (bytes / 1024) + " KB";
        }
        return String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024));
    }

    private void sendAttachment(long chatId, long attachmentId) {
        Optional<AttachmentLocation> found = locateAttachment.locate(attachmentId);
        if (found.isEmpty()) {
            send(renderer.plain(chatId, ATTACHMENT_UNAVAILABLE));
            return;
        }
        AttachmentLocation location = found.get();
        if (location.sizeBytes() != null && location.sizeBytes() > MAX_ENCODED_BYTES) {
            send(renderer.plain(chatId, ATTACHMENT_TOO_LARGE));
            return;
        }
        Result result;
        try {
            result = downloader.download(new Source(location.account(), location.folder(), location.uidValidity(),
                    location.uid(), location.partPath()), MAX_DOCUMENT_BYTES);
        } catch (RuntimeException e) {
            log.warn("Attachment {} could not be downloaded: {}", attachmentId, e.getClass().getSimpleName());
            send(renderer.plain(chatId, DOWNLOAD_FAILED));
            return;
        }
        switch (result) {
            case Downloaded downloaded -> sendDocument(chatId, attachmentId, fileName(location.filename()),
                    downloaded.content());
            case Gone gone -> send(renderer.plain(chatId, ATTACHMENT_GONE));
            case TooLarge tooLarge -> send(renderer.plain(chatId, ATTACHMENT_TOO_LARGE));
        }
    }

    /** A file name Telegram and the user's device accept: no path separators or control characters. */
    static String fileName(String name) {
        if (name == null) {
            return DEFAULT_FILE_NAME;
        }
        String clean = name.replaceAll("[\\p{Cntrl}\\p{Cf}/\\\\]", "_").strip();
        if (clean.isEmpty() || clean.chars().allMatch(c -> c == '.' || c == '_')) {
            return DEFAULT_FILE_NAME;
        }
        if (clean.length() > MAX_FILE_NAME_LENGTH) {
            int end = Character.isHighSurrogate(clean.charAt(MAX_FILE_NAME_LENGTH - 1))
                    ? MAX_FILE_NAME_LENGTH - 1 : MAX_FILE_NAME_LENGTH;
            clean = clean.substring(0, end);
        }
        return clean;
    }

    private void sendDocument(long chatId, long attachmentId, String name, byte[] content) {
        SendDocument document = SendDocument.builder()
                .chatId(chatId)
                .document(new InputFile(new ByteArrayInputStream(content), name))
                .build();
        try {
            telegram.execute(document);
            log.info("Sent attachment {} to chat {} ({} bytes)", attachmentId, chatId, content.length);
        } catch (TelegramApiException e) {
            log.warn("Could not send attachment {} to chat {}: {}", attachmentId, chatId,
                    e.getClass().getSimpleName());
            send(renderer.plain(chatId, DOWNLOAD_FAILED));
        }
    }

    /** Stops the button's loading indicator, with a short notice when {@code text} is not null. */
    private void answer(CallbackQuery query, String text) {
        try {
            telegram.execute(AnswerCallbackQuery.builder().callbackQueryId(query.getId()).text(text).build());
        } catch (TelegramApiException e) {
            log.warn("Could not answer a button press: {}", e.getClass().getSimpleName());
        }
    }

    private void send(SendMessage message) {
        try {
            telegram.execute(message);
        } catch (TelegramApiException e) {
            log.warn("Could not send a message to chat {}: {}", message.getChatId(), e.getClass().getSimpleName());
        }
    }
}
