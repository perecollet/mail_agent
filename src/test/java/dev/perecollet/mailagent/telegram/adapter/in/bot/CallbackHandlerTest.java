package dev.perecollet.mailagent.telegram.adapter.in.bot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.perecollet.mailagent.agent.domain.ReplyReferences.Kind;
import dev.perecollet.mailagent.agent.domain.ReplyReferences.Reference;
import dev.perecollet.mailagent.mail.application.port.in.LocateAttachment;
import dev.perecollet.mailagent.mail.application.port.in.ViewEmail;
import dev.perecollet.mailagent.mail.domain.AttachmentLocation;
import dev.perecollet.mailagent.mail.domain.AttachmentRef;
import dev.perecollet.mailagent.mail.domain.Direction;
import dev.perecollet.mailagent.mail.domain.EmailDetail;
import dev.perecollet.mailagent.telegram.application.port.out.AttachmentDownloadException;
import dev.perecollet.mailagent.telegram.application.port.out.AttachmentDownloader;
import dev.perecollet.mailagent.telegram.application.port.out.AttachmentDownloader.Downloaded;
import dev.perecollet.mailagent.telegram.application.port.out.AttachmentDownloader.Gone;
import dev.perecollet.mailagent.telegram.application.port.out.AttachmentDownloader.Source;
import dev.perecollet.mailagent.telegram.application.port.out.AttachmentDownloader.TooLarge;
import dev.perecollet.mailagent.telegram.application.port.out.TelegramMetrics.UpdateResult;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.invocation.Invocation;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.send.SendDocument;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.api.objects.chat.Chat;
import org.telegram.telegrambots.meta.api.objects.message.InaccessibleMessage;
import org.telegram.telegrambots.meta.api.objects.message.Message;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardRow;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import org.telegram.telegrambots.meta.generics.TelegramClient;

class CallbackHandlerTest {

    private static final long OWNER = 1001L;
    private static final long STRANGER = 2002L;
    private static final OffsetDateTime DATE = OffsetDateTime.parse("2026-03-10T09:15:00+01:00");
    private static final AttachmentLocation INVOICE = new AttachmentLocation(
            33, "main", "INBOX", 7, 42, "2", "invoice.pdf", "application/pdf", 2048L);

    private final ViewEmail viewEmail = mock(ViewEmail.class);
    private final LocateAttachment locate = mock(LocateAttachment.class);
    private final AttachmentDownloader downloader = mock(AttachmentDownloader.class);
    private final TelegramClient telegram = mock(TelegramClient.class);
    private final CallbackHandler handler = new CallbackHandler(
            viewEmail, locate, downloader, telegram, new ReplyRenderer(), Set.of(OWNER));

    // --- who may press ---------------------------------------------------------------------------------------

    @Test
    void ignoresAPressFromAUserOutsideTheAllowlistSilently() {
        assertThat(handler.handle(press(STRANGER, message(STRANGER, "m:5"), "m:5")))
                .isEqualTo(UpdateResult.REJECTED_ALLOWLIST);

        verifyNoInteractions(telegram, viewEmail, locate, downloader);
    }

    @Test
    void refusesAPressOutsideTheOwnersPrivateChat() {
        Message inGroup = message(OWNER, "m:5");
        inGroup.setChat(new Chat(-500L, "group"));

        assertThat(handler.handle(press(OWNER, inGroup, "m:5"))).isEqualTo(UpdateResult.IGNORED);

        assertThat(answers()).containsExactly(CallbackHandler.INVALID_BUTTON);
        verifyNoInteractions(viewEmail, locate, downloader);
    }

    @Test
    void refusesAPressOnAMessageTheBotCanNoLongerRead() {
        CallbackQuery query = press(OWNER, null, "m:5");
        query.setMessage(new InaccessibleMessage(new Chat(OWNER, "private"), 1, 0));

        assertThat(handler.handle(query)).isEqualTo(UpdateResult.IGNORED);

        assertThat(answers()).containsExactly(CallbackHandler.EXPIRED_BUTTON);
        verifyNoInteractions(viewEmail, locate, downloader);
    }

    // --- only ids offered by the message's own buttons -------------------------------------------------------

    @Test
    void refusesAnIdThatIsNotOnThePressedMessage() {
        // a forged callback_data: the message only offers email 5
        handler.handle(press(OWNER, message(OWNER, "m:5"), "m:6"));

        assertThat(answers()).containsExactly(CallbackHandler.INVALID_BUTTON);
        verifyNoInteractions(viewEmail, locate, downloader);
    }

    @Test
    void refusesAPressOnAMessageWithoutButtons() {
        handler.handle(press(OWNER, message(OWNER), "a:33"));

        assertThat(answers()).containsExactly(CallbackHandler.INVALID_BUTTON);
        verifyNoInteractions(viewEmail, locate, downloader);
    }

    @ParameterizedTest
    @ValueSource(strings = {"x:5", "m:", "m:0", "m:-1", "m:5 ", "m:1234567890123456789", "a:5;m:6", "m:05"})
    void refusesMalformedDataEvenIfAButtonCarriesIt(String data) {
        handler.handle(press(OWNER, message(OWNER, data), data));

        assertThat(answers()).containsExactly(CallbackHandler.INVALID_BUTTON);
        verifyNoInteractions(viewEmail, locate, downloader);
    }

    @Test
    void refusesAPressWithoutData() {
        handler.handle(press(OWNER, message(OWNER, "m:5"), null));

        assertThat(answers()).containsExactly(CallbackHandler.INVALID_BUTTON);
    }

    // --- view email ------------------------------------------------------------------------------------------

    @Test
    void showsTheEmailAsPlainTextWithADownloadButtonPerAttachment() {
        when(viewEmail.view(5)).thenReturn(Optional.of(email(List.of(
                new AttachmentRef(33, "invoice.pdf", "application/pdf", 2048),
                new AttachmentRef(34, "photo.jpg", "image/jpeg", 3 * 1024 * 1024)))));

        assertThat(handler.handle(press(OWNER, message(OWNER, "m:4", "m:5"), "m:5"))).isEqualTo(UpdateResult.HANDLED);

        assertThat(answers()).containsExactly((String) null);
        SendMessage sent = messages().getFirst();
        assertThat(sent.getParseMode()).isNull();
        assertThat(sent.getLinkPreviewOptions().getIsDisabled()).isTrue();
        assertThat(sent.getText()).contains("De: Alice <alice@example.org>", "Para: me@example.com",
                "Fecha: 10/03/2026 09:15", "Asunto: Invented subject", "Invented body",
                "[1] invoice.pdf (2 KB)", "[2] photo.jpg (3.0 MB)");
        assertThat(callbackData((InlineKeyboardMarkup) sent.getReplyMarkup())).containsExactly("a:33", "a:34");
        verifyNoInteractions(locate, downloader);
    }

    @Test
    void anEmailThatIsGoneIsReported() {
        when(viewEmail.view(5)).thenReturn(Optional.empty());

        handler.handle(press(OWNER, message(OWNER, "m:5"), "m:5"));

        assertThat(messages()).extracting(SendMessage::getText).containsExactly(CallbackHandler.EMAIL_UNAVAILABLE);
    }

    @Test
    void formatsAnEmailWithoutBodyOrAttachments() {
        EmailDetail email = new EmailDetail(5, DATE, "main", Direction.INBOUND, null, List.of(), List.of(),
                null, true, null, true, List.of());
        List<Reference> buttons = new ArrayList<>();

        String text = CallbackHandler.format(email, buttons);

        assertThat(text).contains("(sin texto)", "(texto recortado)").doesNotContain("De:", "Adjuntos");
        assertThat(buttons).isEmpty();
    }

    @Test
    void listsAtMostOneButtonPerAttachmentWithinTheKeyboardLimitAndSanitizesNames() {
        List<AttachmentRef> many = new ArrayList<>();
        many.add(new AttachmentRef(1, "fake.pdf\n[2] other.pdf", "application/pdf", 10));
        for (int i = 2; i <= ReplyRenderer.MAX_BUTTONS + 3; i++) {
            many.add(new AttachmentRef(i, "f" + i + ".txt", "text/plain", 10));
        }
        List<Reference> buttons = new ArrayList<>();

        String text = CallbackHandler.format(email(many), buttons);

        assertThat(buttons).hasSize(ReplyRenderer.MAX_BUTTONS);
        assertThat(text).contains("[1] fake.pdf_[2] other.pdf (10 B)", "(y 3 adjuntos más)");
    }

    @Test
    void aFailureReadingTheIndexIsReportedToTheUser() {
        when(viewEmail.view(5)).thenThrow(new IllegalStateException("database down"));
        when(locate.locate(33)).thenThrow(new IllegalStateException("database down"));

        assertThat(handler.handle(press(OWNER, message(OWNER, "m:5"), "m:5"))).isEqualTo(UpdateResult.ERROR);
        assertThat(handler.handle(press(OWNER, message(OWNER, "a:33"), "a:33"))).isEqualTo(UpdateResult.ERROR);

        assertThat(messages()).extracting(SendMessage::getText)
                .containsExactly(CallbackHandler.VIEW_FAILED, CallbackHandler.DOWNLOAD_FAILED);
    }

    // --- download attachment ---------------------------------------------------------------------------------

    @Test
    void downloadsTheAttachmentAndSendsItAsADocument() throws Exception {
        when(locate.locate(33)).thenReturn(Optional.of(INVOICE));
        when(downloader.download(new Source("main", "INBOX", 7, 42, "2"), CallbackHandler.MAX_DOCUMENT_BYTES))
                .thenReturn(new Downloaded(new byte[] {1, 2, 3}));

        handler.handle(press(OWNER, message(OWNER, "m:5", "a:33"), "a:33"));

        assertThat(answers()).containsExactly((String) null);
        SendDocument document = documents().getFirst();
        assertThat(document.getChatId()).isEqualTo(String.valueOf(OWNER));
        assertThat(document.getCaption()).isNull();
        assertThat(document.getDocument().getMediaName()).isEqualTo("invoice.pdf");
        assertThat(document.getDocument().getNewMediaStream().readAllBytes()).containsExactly(1, 2, 3);
        assertThat(messages()).isEmpty();
    }

    @Test
    void anAttachmentNoLongerIndexedIsReportedWithoutDownloading() {
        when(locate.locate(33)).thenReturn(Optional.empty());

        handler.handle(press(OWNER, message(OWNER, "a:33"), "a:33"));

        assertThat(messages()).extracting(SendMessage::getText)
                .containsExactly(CallbackHandler.ATTACHMENT_UNAVAILABLE);
        verifyNoInteractions(downloader);
    }

    @Test
    void anAttachmentGoneFromTheServerIsReported() {
        when(locate.locate(33)).thenReturn(Optional.of(INVOICE));
        when(downloader.download(any(), anyInt())).thenReturn(new Gone());

        handler.handle(press(OWNER, message(OWNER, "a:33"), "a:33"));

        assertThat(messages()).extracting(SendMessage::getText).containsExactly(CallbackHandler.ATTACHMENT_GONE);
        assertThat(documents()).isEmpty();
    }

    @Test
    void anAttachmentOverTheTelegramLimitIsNotDownloaded() {
        when(locate.locate(33)).thenReturn(Optional.of(new AttachmentLocation(33, "main", "INBOX", 7, 42, "2",
                "big.zip", "application/zip", CallbackHandler.MAX_ENCODED_BYTES + 1)));

        handler.handle(press(OWNER, message(OWNER, "a:33"), "a:33"));

        assertThat(messages()).extracting(SendMessage::getText)
                .containsExactly(CallbackHandler.ATTACHMENT_TOO_LARGE);
        verifyNoInteractions(downloader);
    }

    @Test
    void aDecodedPartOverTheLimitIsReported() {
        when(locate.locate(33)).thenReturn(Optional.of(INVOICE));
        when(downloader.download(any(), anyInt())).thenReturn(new TooLarge());

        handler.handle(press(OWNER, message(OWNER, "a:33"), "a:33"));

        assertThat(messages()).extracting(SendMessage::getText)
                .containsExactly(CallbackHandler.ATTACHMENT_TOO_LARGE);
    }

    @Test
    void aServerFailureIsReported() {
        when(locate.locate(33)).thenReturn(Optional.of(INVOICE));
        when(downloader.download(any(), anyInt())).thenThrow(new AttachmentDownloadException("down"));

        handler.handle(press(OWNER, message(OWNER, "a:33"), "a:33"));

        assertThat(messages()).extracting(SendMessage::getText).containsExactly(CallbackHandler.DOWNLOAD_FAILED);
    }

    @Test
    void aTelegramFailureSendingTheDocumentIsReported() throws Exception {
        when(locate.locate(33)).thenReturn(Optional.of(INVOICE));
        when(downloader.download(any(), anyInt())).thenReturn(new Downloaded(new byte[] {1}));
        when(telegram.execute(any(SendDocument.class))).thenThrow(new TelegramApiException("rejected"));

        handler.handle(press(OWNER, message(OWNER, "a:33"), "a:33"));

        assertThat(messages()).extracting(SendMessage::getText).containsExactly(CallbackHandler.DOWNLOAD_FAILED);
    }

    @Test
    void aFailingAnswerDoesNotStopTheAction() throws Exception {
        when(telegram.execute(any(AnswerCallbackQuery.class))).thenThrow(new TelegramApiException("late"));
        when(viewEmail.view(5)).thenReturn(Optional.empty());

        handler.handle(press(OWNER, message(OWNER, "m:5"), "m:5"));

        verify(viewEmail).view(5);
    }

    // --- file names ------------------------------------------------------------------------------------------

    @Test
    void fileNamesAreMadeSafe() {
        assertThat(CallbackHandler.fileName(null)).isEqualTo("adjunto");
        assertThat(CallbackHandler.fileName("  ")).isEqualTo("adjunto");
        assertThat(CallbackHandler.fileName("..")).isEqualTo("adjunto");
        assertThat(CallbackHandler.fileName("../../etc/passwd")).isEqualTo(".._.._etc_passwd");
        assertThat(CallbackHandler.fileName("a\\b\nc‮fdp.exe")).isEqualTo("a_b_c_fdp.exe");
        assertThat(CallbackHandler.fileName("factura.pdf")).isEqualTo("factura.pdf");
        assertThat(CallbackHandler.fileName("x".repeat(300))).hasSize(CallbackHandler.MAX_FILE_NAME_LENGTH);
    }

    @Test
    void requiresAnAllowlist() {
        ReplyRenderer renderer = new ReplyRenderer();
        Set<Long> none = Set.of();

        assertThatThrownBy(() -> new CallbackHandler(viewEmail, locate, downloader, telegram, renderer, none))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // --- fixtures --------------------------------------------------------------------------------------------

    private static EmailDetail email(List<AttachmentRef> attachments) {
        return new EmailDetail(5, DATE, "main", Direction.INBOUND, "Alice <alice@example.org>",
                List.of("me@example.com"), List.of(), "Invented subject", false, "Invented body", false, attachments);
    }

    /** A bot message in {@code chatId} with one button per {@code data}. */
    private static Message message(long chatId, String... data) {
        Message message = new Message();
        message.setMessageId(9);
        message.setChat(new Chat(chatId, "private"));
        if (data.length > 0) {
            InlineKeyboardRow row = new InlineKeyboardRow();
            Arrays.stream(data).forEach(d -> row.add(InlineKeyboardButton.builder().text("b").callbackData(d).build()));
            message.setReplyMarkup(InlineKeyboardMarkup.builder().keyboard(List.of(row)).build());
        }
        return message;
    }

    private static CallbackQuery press(long userId, Message message, String data) {
        CallbackQuery query = new CallbackQuery();
        query.setId("q1");
        query.setFrom(new User(userId, "Someone", false));
        query.setMessage(message);
        query.setData(data);
        return query;
    }

    private static List<String> callbackData(InlineKeyboardMarkup markup) {
        return markup.getKeyboard().stream().flatMap(List::stream).map(InlineKeyboardButton::getCallbackData)
                .toList();
    }

    private <T> List<T> sent(Class<T> type) {
        List<T> sent = new ArrayList<>();
        for (Invocation invocation : mockingDetails(telegram).getInvocations()) {
            Object argument = invocation.getArguments().length == 1 ? invocation.getArgument(0) : null;
            if (type.isInstance(argument)) {
                sent.add(type.cast(argument));
            }
        }
        return sent;
    }

    private List<String> answers() {
        return sent(AnswerCallbackQuery.class).stream().map(AnswerCallbackQuery::getText).toList();
    }

    private List<SendMessage> messages() {
        return sent(SendMessage.class);
    }

    private List<SendDocument> documents() {
        return sent(SendDocument.class);
    }
}
