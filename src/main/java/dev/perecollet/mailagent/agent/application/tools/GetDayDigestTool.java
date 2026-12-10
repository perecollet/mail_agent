package dev.perecollet.mailagent.agent.application.tools;

import dev.perecollet.mailagent.mail.application.port.in.GetDayDigest;
import dev.perecollet.mailagent.mail.domain.DayDigest;
import dev.perecollet.mailagent.mail.domain.DayDigestCriteria;
import java.util.Objects;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@code get_day_digest} (design §7): totals, important emails and the other senders with counts. The model
 * writes the summary; protected emails appear by id only.
 */
public final class GetDayDigestTool implements MailTool {

    static final String NAME = "get_day_digest";

    private final GetDayDigest getDayDigest;

    public GetDayDigestTool(GetDayDigest getDayDigest) {
        this.getDayDigest = Objects.requireNonNull(getDayDigest, "getDayDigest");
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public JsonNode execute(ToolArguments arguments) {
        DayDigestCriteria criteria = ToolException.fromDomain(() -> new DayDigestCriteria(
                arguments.date("date"),
                arguments.string("account"),
                arguments.integer("max_important")));
        DayDigest digest = getDayDigest.get(criteria);

        ObjectNode result = EmailJson.object();
        result.put("date", digest.date().toString());
        ObjectNode totals = result.putObject("totals");
        totals.put("received", digest.totals().received());
        totals.put("sent", digest.totals().sent());
        totals.put("important", digest.totals().important());
        totals.put("protected", digest.totals().protectedCount());
        result.set("important", EmailJson.views(digest.important()));
        ArrayNode others = result.putArray("others");
        for (DayDigest.SenderGroup group : digest.others()) {
            others.addObject().put("sender", group.sender()).put("count", group.count());
        }
        result.set("protected", EmailJson.views(digest.protectedEmails()));
        return result;
    }
}
