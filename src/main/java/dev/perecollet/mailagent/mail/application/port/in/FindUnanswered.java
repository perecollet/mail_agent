package dev.perecollet.mailagent.mail.application.port.in;

import dev.perecollet.mailagent.mail.domain.UnansweredCriteria;
import dev.perecollet.mailagent.mail.domain.UnansweredItem;
import java.util.List;

/** {@code find_unanswered}: sent emails without a reply, with whole days waiting. */
public interface FindUnanswered {

    List<UnansweredItem> find(UnansweredCriteria criteria);
}
