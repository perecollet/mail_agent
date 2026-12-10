package dev.perecollet.mailagent.agent.application.service;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The email and attachment ids that tools returned during one run: the only ids the model may cite (design §9).
 *
 * <p>Reads the compact JSON of design §7.1: every object with a numeric {@code id} is an email, except the items of
 * an {@code attachments} array, which are attachments. Not thread-safe; one instance per run.
 */
final class ReturnedIds {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String ATTACHMENTS = "attachments";

    private final Set<Long> mailIds = new HashSet<>();
    private final Set<Long> attachmentIds = new HashSet<>();

    /**
     * Adds the ids of one successful tool result.
     *
     * @return how many emails the result holds
     */
    int add(String resultJson) {
        JsonNode root;
        try {
            root = JSON.readTree(resultJson);
        } catch (JacksonException e) {
            return 0;
        }
        return collect(root, false);
    }

    Set<Long> mailIds() {
        return Set.copyOf(mailIds);
    }

    Set<Long> attachmentIds() {
        return Set.copyOf(attachmentIds);
    }

    private int collect(JsonNode node, boolean attachment) {
        int emails = 0;
        if (node.isObject()) {
            JsonNode id = node.get("id");
            if (id != null && id.isIntegralNumber() && id.canConvertToLong()) {
                if (attachment) {
                    attachmentIds.add(id.longValue());
                } else {
                    mailIds.add(id.longValue());
                    emails++;
                }
            }
            for (Map.Entry<String, JsonNode> property : node.properties()) {
                emails += collect(property.getValue(), ATTACHMENTS.equals(property.getKey()));
            }
        } else if (node.isArray()) {
            for (JsonNode item : node) {
                emails += collect(item, attachment);
            }
        }
        return emails;
    }
}
