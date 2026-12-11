package dev.perecollet.mailagent.agent.application.tools;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;

/**
 * Validates tool arguments against the subset of JSON Schema the tool definitions use (design §7): a flat object
 * with {@code additionalProperties: false}, {@code required}, and properties of type {@code string},
 * {@code integer} or {@code boolean} with {@code enum}, {@code minimum}, {@code maximum} and
 * {@code format: date}. Strings must not contain control characters other than tab and line breaks.
 *
 * <p>{@link #checkSupported} rejects any other keyword at startup, so a schema can never promise a constraint that
 * is silently not enforced. Error messages name the argument and the rule, never the value sent.
 */
final class SchemaValidator {

    private static final Set<String> ROOT_KEYWORDS = Set.of("type", "properties", "required", "additionalProperties");
    private static final Set<String> PROPERTY_KEYWORDS =
            Set.of("type", "description", "default", "enum", "minimum", "maximum", "format");
    private static final Set<String> TYPES = Set.of("string", "integer", "boolean");

    private SchemaValidator() {
    }

    /**
     * Fails if {@code schema} uses anything this validator does not enforce.
     *
     * @throws IllegalStateException naming the tool and the unsupported construct
     */
    static void checkSupported(String tool, JsonNode schema) {
        require(schema.isObject() && "object".equals(schema.path("type").stringValue(null)), tool,
                "input_schema must be of type object");
        for (String keyword : schema.propertyNames()) {
            require(ROOT_KEYWORDS.contains(keyword), tool, "unsupported keyword " + keyword);
        }
        require(schema.path("additionalProperties").isBoolean() && !schema.get("additionalProperties").booleanValue(),
                tool, "additionalProperties must be false");
        JsonNode properties = schema.path("properties");
        require(properties.isObject(), tool, "properties must be an object");
        for (Map.Entry<String, JsonNode> property : properties.properties()) {
            checkProperty(tool, property.getKey(), property.getValue());
        }
        JsonNode required = schema.path("required");
        require(required.isMissingNode() || required.isArray(), tool, "required must be an array");
        for (JsonNode name : required) {
            require(name.isString() && properties.has(name.stringValue()), tool,
                    "required names an undeclared property");
        }
    }

    private static void checkProperty(String tool, String name, JsonNode property) {
        String where = "property " + name + ": ";
        require(property.isObject(), tool, where + "must be an object");
        for (String keyword : property.propertyNames()) {
            require(PROPERTY_KEYWORDS.contains(keyword), tool, where + "unsupported keyword " + keyword);
        }
        String type = property.path("type").stringValue(null);
        require(TYPES.contains(type), tool, where + "unsupported type");
        if (property.has("format")) {
            require("string".equals(type) && "date".equals(property.get("format").stringValue(null)), tool,
                    where + "only string format date is supported");
        }
        if (property.has("minimum") || property.has("maximum")) {
            require("integer".equals(type), tool, where + "minimum and maximum apply to integers only");
            require(property.path("minimum").isMissingNode() || property.get("minimum").isIntegralNumber(), tool,
                    where + "minimum must be an integer");
            require(property.path("maximum").isMissingNode() || property.get("maximum").isIntegralNumber(), tool,
                    where + "maximum must be an integer");
        }
        if (property.has("enum")) {
            JsonNode values = property.get("enum");
            require(values.isArray() && !values.isEmpty(), tool, where + "enum must be a non-empty array");
            for (JsonNode value : values) {
                require(value.isString() && "string".equals(type), tool, where + "enum must list strings");
            }
        }
    }

    /**
     * Checks {@code input} against a schema that passed {@link #checkSupported}. A missing input is an empty object
     * and a JSON {@code null} value is an omitted argument.
     *
     * @throws ToolException naming the first invalid argument
     */
    static ToolArguments validate(JsonNode schema, JsonNode input) {
        if (input == null || input.isNull() || input.isMissingNode()) {
            input = JsonNodeFactory.instance.objectNode();
        }
        if (!input.isObject()) {
            throw invalid("arguments must be a JSON object");
        }
        JsonNode properties = schema.get("properties");
        for (Map.Entry<String, JsonNode> argument : input.properties()) {
            JsonNode property = properties.get(argument.getKey());
            if (property == null) {
                throw invalid("unknown argument; allowed: " + String.join(", ", properties.propertyNames()));
            }
            if (!argument.getValue().isNull()) {
                checkValue(argument.getKey(), property, argument.getValue());
            }
        }
        for (JsonNode name : schema.path("required")) {
            JsonNode value = input.get(name.stringValue());
            if (value == null || value.isNull()) {
                throw invalid("missing required argument " + name.stringValue());
            }
        }
        return new ToolArguments(input);
    }

    private static void checkValue(String name, JsonNode property, JsonNode value) {
        switch (property.get("type").stringValue()) {
            case "string" -> checkString(name, property, value);
            case "integer" -> checkInteger(name, property, value);
            case "boolean" -> {
                if (!value.isBoolean()) {
                    throw invalid(name + " must be a boolean");
                }
            }
            default -> throw new IllegalStateException("type not checked at startup");
        }
    }

    private static void checkString(String name, JsonNode property, JsonNode value) {
        if (!value.isString()) {
            throw invalid(name + " must be a string");
        }
        if (hasControlCharacters(value.stringValue())) {
            throw invalid(name + " must not contain control characters");
        }
        if (property.has("enum")) {
            boolean listed = false;
            for (JsonNode allowed : property.get("enum")) {
                listed |= allowed.stringValue().equals(value.stringValue());
            }
            if (!listed) {
                throw invalid(name + " must be one of " + property.get("enum"));
            }
        }
        if (property.has("format")) {
            try {
                LocalDate.parse(value.stringValue());
            } catch (DateTimeParseException e) {
                throw invalid(name + " must be a date YYYY-MM-DD");
            }
        }
    }

    /** Control characters other than tab and line breaks, such as NUL, which Postgres cannot store. */
    private static boolean hasControlCharacters(String value) {
        return value.chars().anyMatch(c -> Character.isISOControl(c) && c != '\t' && c != '\n' && c != '\r');
    }

    private static void checkInteger(String name, JsonNode property, JsonNode value) {
        if (!value.isIntegralNumber() || !value.canConvertToLong()) {
            throw invalid(name + " must be an integer");
        }
        BigDecimal number = value.decimalValue();
        JsonNode minimum = property.get("minimum");
        if (minimum != null && number.compareTo(minimum.decimalValue()) < 0) {
            throw invalid(name + " must be at least " + minimum);
        }
        JsonNode maximum = property.get("maximum");
        if (maximum != null && number.compareTo(maximum.decimalValue()) > 0) {
            throw invalid(name + " must be at most " + maximum);
        }
    }

    private static ToolException invalid(String reason) {
        return new ToolException("Invalid arguments: " + reason + ".");
    }

    private static void require(boolean condition, String tool, String problem) {
        if (!condition) {
            throw new IllegalStateException("Tool definition " + tool + ": " + problem);
        }
    }
}
