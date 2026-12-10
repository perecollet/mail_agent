package dev.perecollet.mailagent.agent.application.tools;

import dev.perecollet.mailagent.mail.application.port.in.FindUnanswered;
import dev.perecollet.mailagent.mail.application.port.in.GetDayDigest;
import dev.perecollet.mailagent.mail.application.port.in.GetEmail;
import dev.perecollet.mailagent.mail.application.port.in.GetThread;
import dev.perecollet.mailagent.mail.application.port.in.SearchEmails;
import java.util.List;

/** The complete tool set of design §7, in the fixed order the model sees it (stable for prompt caching). */
public final class MailTools {

    private MailTools() {
    }

    public static List<MailTool> of(
            SearchEmails searchEmails,
            GetEmail getEmail,
            GetThread getThread,
            FindUnanswered findUnanswered,
            GetDayDigest getDayDigest) {
        return List.of(
                new SearchEmailsTool(searchEmails),
                new GetEmailTool(getEmail),
                new GetThreadTool(getThread),
                new FindUnansweredTool(findUnanswered),
                new GetDayDigestTool(getDayDigest));
    }
}
