package dev.perecollet.mailagent.mail.application.port.in;

import dev.perecollet.mailagent.mail.domain.AttachmentLocation;
import java.util.Optional;

/**
 * Where an attachment lives on the server, for the bot's "download attachment" button (design §9).
 *
 * <p><strong>Owner only.</strong> Not redacted: the bot uses it on behalf of the allowlisted user, and its result is
 * never given to the model (an ArchUnit rule keeps the agent context from using it).
 */
public interface LocateAttachment {

    /** The non-inline attachment of a live email; empty if unknown, inline or its email is deleted. */
    Optional<AttachmentLocation> locate(long attachmentId);
}
