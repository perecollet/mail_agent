package dev.perecollet.mailagent.mail.application.port.in;

import dev.perecollet.mailagent.mail.domain.ThreadView;
import java.util.Optional;

/**
 * {@code get_thread}: the conversation of an email, oldest first, each message redacted on its own. Named
 * {@code getThread}, not {@code get}: {@link GetEmail#get(long)} has the same parameters and one service
 * implements both.
 */
public interface GetThread {

    Optional<ThreadView> getThread(long emailId);
}
