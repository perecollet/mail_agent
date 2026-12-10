package dev.perecollet.mailagent.agent.application.tools;

import java.util.Objects;
import tools.jackson.databind.JsonNode;

/**
 * A tool as the model sees it, in API format (design §7): the JSON definition with the configured account ids
 * already added as an {@code enum} to its {@code account} parameter.
 *
 * @param inputSchema a private copy: callers must not modify it
 */
public record ToolDefinition(String name, String description, JsonNode inputSchema) {

    public ToolDefinition {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(description, "description");
        Objects.requireNonNull(inputSchema, "inputSchema");
        inputSchema = inputSchema.deepCopy();
    }

    /** A copy of the schema, so the registry's own copy cannot be changed through the accessor. */
    @Override
    public JsonNode inputSchema() {
        return inputSchema.deepCopy();
    }
}
