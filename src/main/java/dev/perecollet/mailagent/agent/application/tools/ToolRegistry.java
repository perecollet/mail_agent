package dev.perecollet.mailagent.agent.application.tools;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The agent's tools (design §7): loads each tool's definition from {@code agent/tools/<name>.json} at startup, adds
 * the configured account ids as an {@code enum} to every {@code account} parameter, validates the model's arguments
 * against the schema and runs the tool.
 *
 * <p>Construction fails if a tool has no definition, a definition is malformed or uses a schema keyword that
 * {@link SchemaValidator} does not enforce. {@link #execute} never throws: errors become a {@link ToolResult} with
 * {@code error = true} and a generic message (design §8), and unexpected failures are logged here, never sent to
 * the model.
 */
public final class ToolRegistry {

    static final String DEFINITIONS = "agent/tools/";

    static final String FAILED = "The tool failed. Try again, or try other arguments.";

    private static final Logger log = LoggerFactory.getLogger(ToolRegistry.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final Map<String, Entry> tools;

    private record Entry(MailTool tool, ToolDefinition definition, JsonNode schema) {
    }

    /** Definitions from the classpath, {@value #DEFINITIONS}{@code <name>.json}. */
    public ToolRegistry(List<MailTool> tools, List<String> accountIds) {
        this(tools, accountIds, ToolRegistry::classpathDefinition);
    }

    /** @param definitions the JSON definition of a tool by name, or {@code null} if there is none */
    ToolRegistry(List<MailTool> tools, List<String> accountIds, Function<String, String> definitions) {
        Objects.requireNonNull(definitions, "definitions");
        List<String> accounts = List.copyOf(accountIds);
        if (accounts.isEmpty()) {
            throw new IllegalArgumentException("at least one account id is required");
        }
        Map<String, Entry> byName = new LinkedHashMap<>();
        for (MailTool tool : tools) {
            String json = definitions.apply(tool.name());
            if (json == null) {
                throw new IllegalStateException("No definition " + DEFINITIONS + tool.name() + ".json");
            }
            Entry entry = load(tool, json, accounts);
            if (byName.putIfAbsent(tool.name(), entry) != null) {
                throw new IllegalArgumentException("Duplicate tool " + tool.name());
            }
        }
        this.tools = Collections.unmodifiableMap(byName);
    }

    /** Every tool definition, in the order the tools were given. */
    public List<ToolDefinition> definitions() {
        return tools.values().stream().map(Entry::definition).toList();
    }

    /**
     * Validates {@code input} against the tool's schema and runs it.
     *
     * @param input the {@code tool_use} input; {@code null} is an empty object
     * @return compact JSON, or an error result the model can act on
     */
    public ToolResult execute(String name, JsonNode input) {
        Entry entry = name == null ? null : tools.get(name);
        if (entry == null) {
            return ToolResult.failure("Unknown tool.");
        }
        try {
            ToolArguments arguments = SchemaValidator.validate(entry.schema(), input);
            return ToolResult.success(JSON.writeValueAsString(entry.tool().execute(arguments)));
        } catch (ToolException e) {
            return ToolResult.failure(e.getMessage());
        } catch (RuntimeException e) {
            log.warn("Tool {} failed", name, e);
            return ToolResult.failure(FAILED);
        }
    }

    private static Entry load(MailTool tool, String json, List<String> accounts) {
        JsonNode root;
        try {
            root = JSON.readTree(json);
        } catch (JacksonException e) {
            throw new IllegalStateException("Tool definition " + tool.name() + " is not valid JSON", e);
        }
        if (!root.isObject() || !tool.name().equals(root.path("name").stringValue(null))) {
            throw new IllegalStateException("Tool definition " + tool.name() + " must have name " + tool.name());
        }
        String description = root.path("description").stringValue(null);
        if (description == null || description.isBlank()) {
            throw new IllegalStateException("Tool definition " + tool.name() + " needs a description");
        }
        JsonNode schema = root.path("input_schema").deepCopy();
        JsonNode account = schema.path("properties").path("account");
        if (account.isObject()) {
            ArrayNode values = ((ObjectNode) account).putArray("enum");
            accounts.forEach(values::add);
        }
        // after adding the enum, so the injected values are checked too
        SchemaValidator.checkSupported(tool.name(), schema);
        return new Entry(tool, new ToolDefinition(tool.name(), description, schema), schema);
    }

    private static String classpathDefinition(String name) {
        String resource = DEFINITIONS + name + ".json";
        try (InputStream in = ToolRegistry.class.getClassLoader().getResourceAsStream(resource)) {
            return in == null ? null : new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + resource, e);
        }
    }
}
