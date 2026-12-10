package dev.perecollet.mailagent.agent.application.port.out;

import java.util.Objects;

/**
 * A tool offered to the model, in the API's terms (design §7).
 *
 * @param name            tool name, e.g. {@code search_emails}
 * @param description     what the tool does, for the model
 * @param inputSchemaJson JSON Schema object of the tool input, as JSON text
 */
public record ToolDefinition(String name, String description, String inputSchemaJson) {

    public ToolDefinition {
        requireNotBlank(name, "name");
        requireNotBlank(description, "description");
        requireNotBlank(inputSchemaJson, "inputSchemaJson");
    }

    private static void requireNotBlank(String value, String field) {
        Objects.requireNonNull(value, field);
        if (value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
    }
}
