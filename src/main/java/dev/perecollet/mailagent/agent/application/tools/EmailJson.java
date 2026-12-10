package dev.perecollet.mailagent.agent.application.tools;

import dev.perecollet.mailagent.mail.domain.AttachmentRef;
import dev.perecollet.mailagent.mail.domain.Direction;
import dev.perecollet.mailagent.mail.domain.EmailDetail;
import dev.perecollet.mailagent.mail.domain.EmailSummary;
import dev.perecollet.mailagent.mail.domain.EmailView;
import dev.perecollet.mailagent.mail.domain.ProtectedEmail;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * Compact JSON of the mail read projections (design §7.1). Keys are fixed snake_case names; text written by third
 * parties only ever appears in string values. Absent values are left out instead of sent as {@code null}.
 *
 * <p>A {@link ProtectedEmail} becomes exactly {@code id}, {@code date}, {@code account} and
 * {@code "protected": true}: no sender, recipients, subject, body or attachment names (design D6).
 */
final class EmailJson {

    /** Local time with offset, to the minute: {@code 2026-09-30T10:12+02:00}. */
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mmXXX");

    private EmailJson() {
    }

    static ObjectNode object() {
        return JsonNodeFactory.instance.objectNode();
    }

    static ArrayNode views(List<? extends EmailView> emails) {
        ArrayNode array = JsonNodeFactory.instance.arrayNode();
        emails.forEach(email -> array.add(view(email)));
        return array;
    }

    static ObjectNode view(EmailView email) {
        return switch (email) {
            case EmailSummary summary -> summary(summary);
            case EmailDetail detail -> detail(detail);
            case ProtectedEmail redacted -> redacted(redacted);
        };
    }

    static String dateTime(OffsetDateTime dateTime) {
        return DATE_TIME.format(dateTime);
    }

    private static ObjectNode summary(EmailSummary email) {
        ObjectNode json = header(email.id(), email.date(), email.account());
        json.put("direction", direction(email.direction()));
        putIfPresent(json, "from", email.sender());
        strings(json, "recipients", email.recipients());
        putIfPresent(json, "subject", email.subject());
        json.put("read", email.read());
        json.put("has_attachments", email.hasAttachments());
        putIfPresent(json, "snippet", email.snippet());
        return json;
    }

    private static ObjectNode detail(EmailDetail email) {
        ObjectNode json = header(email.id(), email.date(), email.account());
        json.put("direction", direction(email.direction()));
        putIfPresent(json, "from", email.sender());
        strings(json, "to", email.to());
        strings(json, "cc", email.cc());
        putIfPresent(json, "subject", email.subject());
        json.put("read", email.read());
        putIfPresent(json, "body", email.bodyStripped());
        if (email.bodyTruncated()) {
            json.put("body_truncated", true);
        }
        ArrayNode attachments = json.putArray("attachments");
        for (AttachmentRef attachment : email.attachments()) {
            ObjectNode item = attachments.addObject();
            item.put("id", attachment.id());
            putIfPresent(item, "name", attachment.filename());
            putIfPresent(item, "type", attachment.contentType());
            item.put("size", attachment.sizeBytes());
        }
        return json;
    }

    private static ObjectNode redacted(ProtectedEmail email) {
        ObjectNode json = header(email.id(), email.date(), email.account());
        json.put("protected", true);
        return json;
    }

    private static ObjectNode header(long id, OffsetDateTime date, String account) {
        ObjectNode json = object();
        json.put("id", id);
        json.put("date", dateTime(date));
        json.put("account", account);
        return json;
    }

    private static String direction(Direction direction) {
        return direction.name().toLowerCase(Locale.ROOT);
    }

    private static void strings(ObjectNode json, String key, List<String> values) {
        if (!values.isEmpty()) {
            ArrayNode array = json.putArray(key);
            values.forEach(array::add);
        }
    }

    private static void putIfPresent(ObjectNode json, String key, String value) {
        if (value != null) {
            json.put(key, value);
        }
    }
}
