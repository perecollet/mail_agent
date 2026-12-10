package dev.perecollet.mailagent.agent.application.tools;

import dev.perecollet.mailagent.mail.application.port.in.FindUnanswered;
import dev.perecollet.mailagent.mail.domain.UnansweredCriteria;
import dev.perecollet.mailagent.mail.domain.UnansweredItem;
import java.util.Objects;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@code find_unanswered} (design §7): sent emails without a reply, each with its whole days waiting. A protected
 * email keeps the redacted form of §7.1 plus {@code days_waiting}, which only restates its date.
 */
public final class FindUnansweredTool implements MailTool {

    static final String NAME = "find_unanswered";

    private final FindUnanswered findUnanswered;

    public FindUnansweredTool(FindUnanswered findUnanswered) {
        this.findUnanswered = Objects.requireNonNull(findUnanswered, "findUnanswered");
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public JsonNode execute(ToolArguments arguments) {
        UnansweredCriteria criteria = ToolException.fromDomain(() -> new UnansweredCriteria(
                arguments.date("since"),
                arguments.date("until"),
                arguments.string("account"),
                arguments.string("to"),
                arguments.integer("min_age_hours"),
                arguments.integer("limit")));
        ObjectNode result = EmailJson.object();
        ArrayNode emails = result.putArray("emails");
        for (UnansweredItem item : findUnanswered.find(criteria)) {
            emails.add(EmailJson.view(item.email()).put("days_waiting", item.daysWaiting()));
        }
        return result;
    }
}
