package dev.perecollet.mailagent.sync.adapter.out.imap;

import jakarta.mail.MessagingException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Error policy for the IMAP adapter: a library exception is never kept as the cause of a
 * {@code MailServerException}, because its message (and its causes') may repeat server replies, logins, folder
 * names, search terms or message data, which would reach the logs and {@code sync_run} through the stack trace.
 * Only the description built here is kept.
 */
final class ImapFailure {

    /** A bracketed response code such as {@code [AUTHENTICATIONFAILED]} (RFC 3501 §7.1, RFC 5530). */
    private static final Pattern RESPONSE_CODE = Pattern.compile("\\[([A-Z][A-Z-]{1,40})[\\] ]");

    /**
     * Response codes that may be copied into an error: fixed atoms defined by the IMAP RFCs. Anything else in
     * brackets could be text from the mailbox (a folder name, a search term), so it is never kept.
     */
    private static final Set<String> KNOWN_RESPONSE_CODES = Set.of(
            "ALERT", "BADCHARSET", "PARSE", "READ-ONLY", "TRYCREATE", "AUTHENTICATIONFAILED", "AUTHORIZATIONFAILED",
            "EXPIRED", "PRIVACYREQUIRED", "CONTACTADMIN", "NOPERM", "INUSE", "EXPUNGEISSUED", "CORRUPTION",
            "SERVERBUG", "CLIENTBUG", "CANNOT", "LIMIT", "OVERQUOTA", "ALREADYEXISTS", "NONEXISTENT", "UNAVAILABLE",
            "THROTTLED", "CLOSED");

    private ImapFailure() {
    }

    /**
     * What may be logged of a library failure: the class name of the exception and of its causes and, if any of
     * their messages has one, a standard IMAP response code. Never the messages themselves.
     */
    static String describe(Throwable failure) {
        if (failure == null) {
            return "no cause";
        }
        List<String> types = new ArrayList<>();
        String code = null;
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable cause = failure; cause != null && seen.add(cause); cause = next(cause)) {
            types.add(typeName(cause));
            if (code == null) {
                code = responseCode(cause.getMessage());
            }
        }
        String chain = String.join(" <- ", types);
        return code == null ? chain : chain + " [" + code + "]";
    }

    private static Throwable next(Throwable failure) {
        if (failure.getCause() != null) {
            return failure.getCause();
        }
        return failure instanceof MessagingException messaging ? messaging.getNextException() : null;
    }

    private static String responseCode(String message) {
        if (message == null) {
            return null;
        }
        Matcher matcher = RESPONSE_CODE.matcher(message);
        while (matcher.find()) {
            if (KNOWN_RESPONSE_CODES.contains(matcher.group(1))) {
                return matcher.group(1);
            }
        }
        return null;
    }

    /** The simple name, or the full name for anonymous classes, whose simple name is empty. */
    private static String typeName(Throwable failure) {
        String simple = failure.getClass().getSimpleName();
        return simple.isEmpty() ? failure.getClass().getName() : simple;
    }
}
