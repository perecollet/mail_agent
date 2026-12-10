package dev.perecollet.mailagent.agent.application.tools;

import dev.perecollet.mailagent.mail.application.port.in.SearchEmails;
import dev.perecollet.mailagent.mail.domain.Direction;
import dev.perecollet.mailagent.mail.domain.SearchCriteria;
import java.util.Objects;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** {@code search_emails} (design §7): summaries, newest first, protected emails redacted. */
public final class SearchEmailsTool implements MailTool {

    static final String NAME = "search_emails";

    private final SearchEmails searchEmails;

    public SearchEmailsTool(SearchEmails searchEmails) {
        this.searchEmails = Objects.requireNonNull(searchEmails, "searchEmails");
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public JsonNode execute(ToolArguments arguments) {
        SearchCriteria criteria = ToolException.fromDomain(() -> new SearchCriteria(
                arguments.string("account"),
                arguments.string("from"),
                arguments.string("to"),
                arguments.string("subject"),
                arguments.string("text"),
                direction(arguments.string("direction")),
                arguments.date("since"),
                arguments.date("until"),
                Boolean.TRUE.equals(arguments.bool("unread_only")),
                arguments.bool("has_attachments"),
                arguments.integer("limit")));
        if (!hasFilter(criteria)) {
            throw new ToolException("Invalid arguments: provide at least one filter.");
        }
        ObjectNode result = EmailJson.object();
        result.set("emails", EmailJson.views(searchEmails.search(criteria)));
        return result;
    }

    /** {@code "any"} and an omitted direction both mean no filter. */
    private static Direction direction(String value) {
        return switch (value) {
            case null -> null;
            case "any" -> null;
            case "inbound" -> Direction.INBOUND;
            case "outbound" -> Direction.OUTBOUND;
            default -> throw new IllegalStateException("direction not covered by the schema enum");
        };
    }

    private static boolean hasFilter(SearchCriteria criteria) {
        return criteria.account() != null || criteria.from() != null || criteria.to() != null
                || criteria.subject() != null || criteria.text() != null || criteria.direction() != null
                || criteria.since() != null || criteria.until() != null || criteria.unreadOnly()
                || criteria.hasAttachments() != null;
    }
}
