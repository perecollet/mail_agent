package dev.perecollet.mailagent.mail.application.port.in;

import dev.perecollet.mailagent.mail.domain.EmailView;
import java.util.Optional;

/** {@code get_email}: an {@code EmailDetail}, or a {@code ProtectedEmail} (design §7, D6). */
public interface GetEmail {

    Optional<EmailView> get(long id);
}
