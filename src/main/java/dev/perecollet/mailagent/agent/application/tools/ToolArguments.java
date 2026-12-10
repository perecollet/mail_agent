package dev.perecollet.mailagent.agent.application.tools;

import java.time.LocalDate;
import tools.jackson.databind.JsonNode;

/**
 * Arguments of one tool call after {@link SchemaValidator} accepted them: every value has the type and bounds its
 * schema declares, so the accessors only convert. An absent argument, or one sent as JSON {@code null}, is
 * {@code null}: defaults are applied by the domain criteria.
 */
public final class ToolArguments {

    private final JsonNode values;

    ToolArguments(JsonNode values) {
        this.values = values.deepCopy();
    }

    public String string(String name) {
        JsonNode value = value(name);
        return value == null ? null : value.stringValue();
    }

    public Integer integer(String name) {
        JsonNode value = value(name);
        if (value == null) {
            return null;
        }
        if (!value.canConvertToInt()) {
            throw new ToolException("Invalid arguments: " + name + " is too large.");
        }
        return value.intValue();
    }

    public Long longInteger(String name) {
        JsonNode value = value(name);
        return value == null ? null : value.longValue();
    }

    public Boolean bool(String name) {
        JsonNode value = value(name);
        return value == null ? null : value.booleanValue();
    }

    /** A {@code format: date} string, already checked to be a valid {@code YYYY-MM-DD}. */
    public LocalDate date(String name) {
        String value = string(name);
        return value == null ? null : LocalDate.parse(value);
    }

    private JsonNode value(String name) {
        JsonNode value = values.get(name);
        return value == null || value.isNull() ? null : value;
    }
}
