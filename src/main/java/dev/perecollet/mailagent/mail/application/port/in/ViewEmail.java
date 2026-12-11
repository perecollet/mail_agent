package dev.perecollet.mailagent.mail.application.port.in;

import dev.perecollet.mailagent.mail.domain.EmailDetail;
import java.util.Optional;

/**
 * One email as the bot's "view email" button shows it to the user (design §9), without going through the model.
 *
 * <p><strong>Owner only.</strong> Protected emails are not redacted here: the allowlisted user owns the mailbox. The
 * result is never given to the model (an ArchUnit rule keeps the agent context from using this port); the agent
 * reads emails through {@link GetEmail}, which redacts them.
 */
public interface ViewEmail {

    /** The email with its body cut to {@link EmailDetail#MAX_BODY_CHARS}; empty if unknown or deleted. */
    Optional<EmailDetail> view(long id);
}
