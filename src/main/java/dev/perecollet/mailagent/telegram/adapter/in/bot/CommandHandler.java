package dev.perecollet.mailagent.telegram.adapter.in.bot;

import dev.perecollet.mailagent.agent.application.port.in.GetSpending;
import dev.perecollet.mailagent.agent.application.port.in.ResetConversation;
import dev.perecollet.mailagent.agent.domain.Spending;
import dev.perecollet.mailagent.sync.application.port.in.GetSyncStatus;
import dev.perecollet.mailagent.sync.domain.FolderSyncStatus;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;

/**
 * The bot's commands (design §9), in Spanish: {@code /reset} closes the conversation, {@code /coste} shows the API
 * spend, {@code /estado} the last sync of every folder and the latest failure of each kind of run not followed by a
 * success, and {@code /help} (also {@code /start}, which Telegram
 * sends on the first contact) lists them. Unknown commands get the help text.
 *
 * <p>Commands never reach the model. The caller has already checked the chat against the allowlist. Every reply
 * is plain text, rendered by {@link ReplyRenderer}. A failing use case gets a short notice; only the type of the
 * error is logged.
 */
public class CommandHandler {

    private static final Logger log = LoggerFactory.getLogger(CommandHandler.class);

    static final String HELP = """
            Pregúntame lo que quieras sobre tu correo, por ejemplo: "¿qué facturas me han llegado este mes?".

            Comandos:
            /reset - empieza una conversación nueva (olvida las preguntas anteriores)
            /coste - gasto de la API de hoy y de este mes
            /estado - última sincronización de cada carpeta y errores
            /help - esta ayuda""";
    static final String UNKNOWN = "No conozco ese comando.\n\n" + HELP;
    static final String RESET_DONE = "Conversación reiniciada: la próxima pregunta empieza de cero.";
    static final String NOTHING_TO_RESET = "No había ninguna conversación abierta: la próxima pregunta empieza de cero.";
    static final String NO_FOLDERS = "Todavía no se ha sincronizado ninguna carpeta.";
    static final String FAILED = "No he podido ejecutar el comando. Inténtalo de nuevo en un rato.";

    /** Longest error type shown; a stored message is {@code "<ExceptionType>: <detail>"}. */
    static final int MAX_ERROR_CHARS = 80;

    private static final Locale SPANISH = Locale.forLanguageTag("es-ES");
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm", SPANISH);

    private final ResetConversation resetConversation;
    private final GetSpending getSpending;
    private final GetSyncStatus getSyncStatus;
    private final ReplyRenderer renderer;
    private final ZoneId zone;

    public CommandHandler(ResetConversation resetConversation, GetSpending getSpending, GetSyncStatus getSyncStatus,
            ReplyRenderer renderer, ZoneId zone) {
        this.resetConversation = Objects.requireNonNull(resetConversation, "resetConversation");
        this.getSpending = Objects.requireNonNull(getSpending, "getSpending");
        this.getSyncStatus = Objects.requireNonNull(getSyncStatus, "getSyncStatus");
        this.renderer = Objects.requireNonNull(renderer, "renderer");
        this.zone = Objects.requireNonNull(zone, "zone");
    }

    /**
     * Runs the command at the start of {@code text} and returns the reply.
     *
     * @param text a message starting with {@code /}; anything after the command name is ignored
     */
    public List<SendMessage> handle(long chatId, String text) {
        Objects.requireNonNull(text, "text");
        String command = commandName(text);
        String reply;
        try {
            reply = switch (command) {
                case "/reset" -> reset(chatId);
                case "/coste" -> spending();
                case "/estado" -> syncStatus();
                case "/help", "/start" -> HELP;
                default -> UNKNOWN;
            };
        } catch (RuntimeException e) {
            log.error("Command {} failed: {}", command, e.getClass().getName());
            reply = FAILED;
        }
        return renderer.text(chatId, reply);
    }

    /**
     * The command in lower case, without arguments or the {@code @botname} suffix Telegram adds in menus. Only a
     * known command is returned as typed; anything else becomes an empty name, so user text never reaches a log.
     */
    static String commandName(String text) {
        String first = text.strip().split("\\s+", 2)[0];
        int at = first.indexOf('@');
        String name = (at < 0 ? first : first.substring(0, at)).toLowerCase(Locale.ROOT);
        return switch (name) {
            case "/reset", "/coste", "/estado", "/help", "/start" -> name;
            default -> "";
        };
    }

    private String reset(long chatId) {
        return resetConversation.reset(chatId) ? RESET_DONE : NOTHING_TO_RESET;
    }

    private String spending() {
        Spending spending = getSpending.spending();
        String today = "Hoy: %s USD de un presupuesto diario de %s USD".formatted(
                usd(spending.today()), usd(spending.dailyBudget()));
        String note = spending.budgetExhausted()
                ? "\nPresupuesto de hoy agotado: no responderé preguntas hasta mañana."
                : "";
        return "Gasto de la API de Claude\n" + today + "\nEste mes: " + usd(spending.thisMonth()) + " USD" + note;
    }

    private String syncStatus() {
        List<FolderSyncStatus> folders = getSyncStatus.folders();
        if (folders.isEmpty()) {
            return NO_FOLDERS;
        }
        StringBuilder text = new StringBuilder("Estado de la sincronización");
        for (FolderSyncStatus folder : folders) {
            text.append("\n\n").append(folder.accountId()).append(" · ").append(folder.folderName())
                    .append("\nÚltima sincronización: ").append(dateTime(folder.lastSyncedAt()));
            for (FolderSyncStatus.FailedRun failure : folder.failures()) {
                text.append("\nError (").append(kind(failure)).append(", ").append(dateTime(failure.finishedAt()))
                        .append("): ").append(errorType(failure.errorMessage()));
            }
        }
        return text.toString();
    }

    private String dateTime(Instant instant) {
        return instant == null ? "nunca" : DATE_TIME.format(instant.atZone(zone));
    }

    private static String kind(FolderSyncStatus.FailedRun failure) {
        return switch (failure.kind()) {
            case INCREMENTAL -> "correos nuevos";
            case FLAGS -> "estado de lectura";
            case RECONCILE -> "reconciliación";
        };
    }

    /**
     * Only the exception type of a stored error: its detail may name the IMAP host or user, which should not leave
     * the server; it stays in {@code sync_run} and the logs.
     */
    static String errorType(String error) {
        int colon = error.indexOf(':');
        String type = (colon < 0 ? error : error.substring(0, colon)).strip();
        if (type.isEmpty() || type.contains(" ") || type.length() > MAX_ERROR_CHARS) {
            return "error desconocido";
        }
        return type;
    }

    /** Four decimals, with a comma: a question costs fractions of a cent. */
    private static String usd(BigDecimal amount) {
        return amount.setScale(4, RoundingMode.HALF_UP).toPlainString().replace('.', ',');
    }
}
