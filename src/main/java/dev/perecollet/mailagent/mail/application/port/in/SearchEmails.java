package dev.perecollet.mailagent.mail.application.port.in;

import dev.perecollet.mailagent.mail.domain.EmailView;
import dev.perecollet.mailagent.mail.domain.SearchCriteria;
import java.util.List;

/** {@code search_emails}: summaries, or {@code ProtectedEmail} for protected emails (design §7, D6). */
public interface SearchEmails {

    List<EmailView> search(SearchCriteria criteria);
}
