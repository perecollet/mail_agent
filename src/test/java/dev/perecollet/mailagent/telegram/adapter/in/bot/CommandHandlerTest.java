package dev.perecollet.mailagent.telegram.adapter.in.bot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.perecollet.mailagent.agent.application.port.in.GetSpending;
import dev.perecollet.mailagent.agent.application.port.in.ResetConversation;
import dev.perecollet.mailagent.agent.domain.Spending;
import dev.perecollet.mailagent.sync.application.port.in.GetSyncStatus;
import dev.perecollet.mailagent.sync.domain.FolderSyncStatus;
import dev.perecollet.mailagent.sync.domain.FolderSyncStatus.FailedRun;
import dev.perecollet.mailagent.sync.domain.SyncKind;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;

class CommandHandlerTest {

    private static final long CHAT = 1001L;
    private static final ZoneId MADRID = ZoneId.of("Europe/Madrid");

    private final ResetConversation reset = mock(ResetConversation.class);
    private final GetSpending spending = mock(GetSpending.class);
    private final GetSyncStatus syncStatus = mock(GetSyncStatus.class);
    private final CommandHandler handler =
            new CommandHandler(reset, spending, syncStatus, new ReplyRenderer(), MADRID);

    @Test
    void resetClosesTheConversationOfTheChat() {
        when(reset.reset(CHAT)).thenReturn(true);

        assertThat(text(handler.handle(CHAT, "/reset"))).isEqualTo(CommandHandler.RESET_DONE);
        verify(reset).reset(CHAT);
    }

    @Test
    void resetSaysSoWhenNoConversationWasOpen() {
        when(reset.reset(CHAT)).thenReturn(false);

        assertThat(text(handler.handle(CHAT, "/reset"))).isEqualTo(CommandHandler.NOTHING_TO_RESET);
    }

    @Test
    void costeShowsTodayAgainstTheBudgetAndThisMonth() {
        when(spending.spending()).thenReturn(
                new Spending(new BigDecimal("0.01234"), new BigDecimal("1.5"), new BigDecimal("1.00")));

        String text = text(handler.handle(CHAT, "/coste"));

        assertThat(text).contains("Hoy: 0,0123 USD de un presupuesto diario de 1,0000 USD")
                .contains("Este mes: 1,5000 USD")
                .doesNotContain("agotado");
    }

    @Test
    void costeWarnsWhenTheBudgetIsExhausted() {
        when(spending.spending()).thenReturn(
                new Spending(new BigDecimal("1.00"), new BigDecimal("3"), new BigDecimal("1.00")));

        assertThat(text(handler.handle(CHAT, "/coste"))).contains("Presupuesto de hoy agotado");
    }

    @Test
    void estadoListsTheLastSyncOfEachFolderInTheLocalZoneAndItsLastError() {
        Instant synced = Instant.parse("2026-03-01T09:15:00Z");
        Instant failed = Instant.parse("2026-03-01T10:00:00Z");
        when(syncStatus.folders()).thenReturn(List.of(
                new FolderSyncStatus("acct-a", "INBOX", synced, List.of()),
                new FolderSyncStatus("acct-a", "Sent", synced, List.of(
                        new FailedRun(SyncKind.INCREMENTAL, failed, "MailServerException: login failed for user@mail.example.test"),
                        new FailedRun(SyncKind.RECONCILE, synced, "IllegalStateException"))),
                new FolderSyncStatus("acct-b", "INBOX", null, List.of())));

        String text = text(handler.handle(CHAT, "/estado"));

        assertThat(text).isEqualTo("""
                Estado de la sincronización

                acct-a · INBOX
                Última sincronización: 01/03/2026 10:15

                acct-a · Sent
                Última sincronización: 01/03/2026 10:15
                Error (correos nuevos, 01/03/2026 11:00): MailServerException
                Error (reconciliación, 01/03/2026 10:15): IllegalStateException

                acct-b · INBOX
                Última sincronización: nunca""");
    }

    @Test
    void estadoNeverShowsTheDetailOfAnError() {
        Instant at = Instant.parse("2026-03-01T09:15:00Z");
        when(syncStatus.folders()).thenReturn(List.of(new FolderSyncStatus("acct-a", "INBOX", at,
                List.of(new FailedRun(SyncKind.FLAGS, at, "AuthenticationFailedException: user@imap.example.test")))));

        String text = text(handler.handle(CHAT, "/estado"));

        assertThat(text).contains("estado de lectura").endsWith("AuthenticationFailedException")
                .doesNotContain("example.test");
    }

    @ParameterizedTest
    @ValueSource(strings = {"free text without a type", ": no type", "   "})
    void anErrorWithoutARecognizableTypeIsShownAsUnknown(String error) {
        assertThat(CommandHandler.errorType(error)).isEqualTo("error desconocido");
    }

    @Test
    void estadoSaysSoWhenNothingWasSyncedYet() {
        when(syncStatus.folders()).thenReturn(List.of());

        assertThat(text(handler.handle(CHAT, "/estado"))).isEqualTo(CommandHandler.NO_FOLDERS);
    }

    @Test
    void estadoSplitsAStatusLongerThanOneMessage() {
        Instant at = Instant.parse("2026-03-01T09:15:00Z");
        when(syncStatus.folders()).thenReturn(IntStream.range(0, 60)
                .mapToObj(i -> new FolderSyncStatus("acct", "Folder " + i, at,
                        List.of(new FailedRun(SyncKind.INCREMENTAL, at, "e".repeat(150)))))
                .toList());

        List<SendMessage> messages = handler.handle(CHAT, "/estado");

        assertThat(messages).hasSizeGreaterThan(1)
                .allSatisfy(message -> assertThat(message.getText()).hasSizeLessThanOrEqualTo(4096));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/help", "/start", "/HELP", "/help@mail_agent_bot", "  /help extra words"})
    void helpListsTheCommands(String command) {
        String text = text(handler.handle(CHAT, command));

        assertThat(text).isEqualTo(CommandHandler.HELP).contains("/reset", "/coste", "/estado", "/help");
        verifyNoInteractions(reset, spending, syncStatus);
    }

    @Test
    void commandsAcceptTheBotNameSuffixAndArguments() {
        when(reset.reset(CHAT)).thenReturn(true);

        handler.handle(CHAT, "/reset@mail_agent_bot now");

        verify(reset).reset(CHAT);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/borrar", "/", "/resetear", "/coste_total"})
    void unknownCommandsGetTheHelp(String command) {
        assertThat(text(handler.handle(CHAT, command))).isEqualTo(CommandHandler.UNKNOWN);
        verify(reset, never()).reset(anyLong());
        verifyNoInteractions(spending, syncStatus);
    }

    @Test
    void aFailingUseCaseGetsANotice() {
        when(spending.spending()).thenThrow(new IllegalStateException("database down"));

        assertThat(text(handler.handle(CHAT, "/coste"))).isEqualTo(CommandHandler.FAILED);
    }

    @Test
    void repliesArePlainTextWithoutLinkPreviewsInTheSameChat() {
        List<SendMessage> messages = handler.handle(CHAT, "/help");

        assertThat(messages).singleElement().satisfies(message -> {
            assertThat(message.getChatId()).isEqualTo(String.valueOf(CHAT));
            assertThat(message.getParseMode()).isNull();
            assertThat(message.getLinkPreviewOptions().getIsDisabled()).isTrue();
            assertThat(message.getReplyMarkup()).isNull();
        });
    }

    private static String text(List<SendMessage> messages) {
        assertThat(messages).hasSize(1);
        return messages.getFirst().getText();
    }
}
