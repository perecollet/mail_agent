package dev.perecollet.mailagent.agent.application.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import dev.perecollet.mailagent.mail.application.port.in.FindUnanswered;
import dev.perecollet.mailagent.mail.application.port.in.GetDayDigest;
import dev.perecollet.mailagent.mail.application.port.in.GetEmail;
import dev.perecollet.mailagent.mail.application.port.in.GetThread;
import dev.perecollet.mailagent.mail.application.port.in.SearchEmails;
import dev.perecollet.mailagent.mail.domain.QueryLimits;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;

class ToolRegistryTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Path DEFINITIONS = Path.of("src/main/resources", ToolRegistry.DEFINITIONS);

    private static List<MailTool> allTools() {
        return MailTools.of(mock(SearchEmails.class), mock(GetEmail.class), mock(GetThread.class),
                mock(FindUnanswered.class), mock(GetDayDigest.class));
    }

    private static JsonNode json(String text) {
        return JSON.readTree(text);
    }

    /** A tool that echoes its arguments, with an inline definition. */
    private static final class EchoTool implements MailTool {

        @Override
        public String name() {
            return "echo";
        }

        @Override
        public JsonNode execute(ToolArguments arguments) {
            return JsonNodeFactory.instance.objectNode()
                    .put("account", arguments.string("account"))
                    .put("limit", arguments.integer("limit"))
                    .put("day", String.valueOf(arguments.date("day")))
                    .put("flag", arguments.bool("flag"));
        }
    }

    private static final String ECHO = """
            {"name": "echo", "description": "Echo.", "input_schema": {
              "type": "object",
              "properties": {
                "account": {"type": "string"},
                "limit": {"type": "integer", "minimum": 1, "maximum": 25, "default": 10},
                "day": {"type": "string", "format": "date"},
                "flag": {"type": "boolean"},
                "mode": {"type": "string", "enum": ["a", "b"]}
              },
              "required": ["day"],
              "additionalProperties": false}}""";

    private static ToolRegistry registry(MailTool tool, String definition) {
        return new ToolRegistry(List.of(tool), List.of("gmail", "icloud"), Map.of(tool.name(), definition)::get);
    }

    private static ToolRegistry echo() {
        return registry(new EchoTool(), ECHO);
    }

    // --- definitions -----------------------------------------------------------------------------------------

    @Test
    void everyDefinitionFileHasATool() throws IOException {
        List<String> files;
        try (Stream<Path> paths = Files.list(DEFINITIONS)) {
            files = paths.map(path -> path.getFileName().toString()).toList();
        }
        List<String> tools = allTools().stream().map(tool -> tool.name() + ".json").toList();

        assertThat(files).containsExactlyInAnyOrderElementsOf(tools);
    }

    @Test
    void everyToolLoadsItsDefinitionFromTheClasspath() {
        ToolRegistry registry = new ToolRegistry(allTools(), List.of("gmail"));

        assertThat(registry.definitions()).extracting(ToolDefinition::name).containsExactly(
                "search_emails", "get_email", "get_thread", "find_unanswered", "get_day_digest");
        assertThat(registry.definitions()).allSatisfy(definition -> {
            assertThat(definition.description()).isNotBlank();
            assertThat(definition.inputSchema().path("type").stringValue()).isEqualTo("object");
        });
    }

    @Test
    void accountIdsBecomeTheEnumOfEveryAccountParameter() {
        ToolRegistry registry = new ToolRegistry(allTools(), List.of("gmail", "icloud", "movistar"));

        List<ToolDefinition> withAccount = registry.definitions().stream()
                .filter(definition -> definition.inputSchema().path("properties").has("account"))
                .toList();
        assertThat(withAccount).extracting(ToolDefinition::name)
                .containsExactlyInAnyOrder("search_emails", "find_unanswered", "get_day_digest");
        assertThat(withAccount).allSatisfy(definition -> assertThat(
                definition.inputSchema().path("properties").path("account").path("enum"))
                .isEqualTo(json("[\"gmail\", \"icloud\", \"movistar\"]")));
    }

    @Test
    void listLimitsMatchTheDomainLimits() {
        ToolRegistry registry = new ToolRegistry(allTools(), List.of("gmail"));

        registry.definitions().forEach(definition -> definition.inputSchema().path("properties").properties()
                .stream()
                .filter(property -> List.of("limit", "max_important").contains(property.getKey()))
                .forEach(property -> {
                    assertThat(property.getValue().path("minimum").intValue()).isEqualTo(1);
                    assertThat(property.getValue().path("maximum").intValue()).isEqualTo(QueryLimits.MAX_LIMIT);
                    assertThat(property.getValue().path("default").intValue()).isEqualTo(QueryLimits.DEFAULT_LIMIT);
                }));
    }

    @Test
    void definitionsCannotBeChangedFromOutside() {
        ToolRegistry registry = echo();

        ((tools.jackson.databind.node.ObjectNode) registry.definitions().getFirst().inputSchema())
                .put("additionalProperties", true);

        assertThat(registry.definitions().getFirst().inputSchema().path("additionalProperties").booleanValue())
                .isFalse();
        assertThat(registry.execute("echo", json("{\"day\": \"2026-03-01\", \"other\": 1}")).error()).isTrue();
    }

    @Test
    void aToolWithoutDefinitionFailsStartup() {
        assertThatThrownBy(() -> new ToolRegistry(List.of(new EchoTool()), List.of("gmail")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("agent/tools/echo.json");
    }

    @Test
    void aDefinitionWithAnotherNameFailsStartup() {
        assertThatThrownBy(() -> registry(new EchoTool(), ECHO.replace("\"echo\"", "\"other\"")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("must have name echo");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "\"additionalProperties\": false}}|\"additionalProperties\": true}}",
        "\"flag\": {\"type\": \"boolean\"}|\"flag\": {\"type\": \"number\"}",
        "\"flag\": {\"type\": \"boolean\"}|\"flag\": {\"type\": \"string\", \"pattern\": \"x\"}",
        "\"format\": \"date\"|\"format\": \"email\"",
        "\"required\": [\"day\"]|\"required\": [\"missing\"]",
        "\"type\": \"object\",|\"type\": \"object\", \"oneOf\": [],"
    })
    void aSchemaThatPromisesUnenforcedConstraintsFailsStartup(String replacement) {
        String[] parts = replacement.split("\\|");
        String broken = ECHO.replace(parts[0], parts[1]);
        assertThat(broken).isNotEqualTo(ECHO);

        assertThatThrownBy(() -> registry(new EchoTool(), broken))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageStartingWith("Tool definition echo:");
    }

    @Test
    void duplicateToolsAndMissingAccountsAreRejected() {
        assertThatThrownBy(() -> new ToolRegistry(List.of(new EchoTool(), new EchoTool()), List.of("gmail"),
                Map.of("echo", ECHO)::get)).hasMessageContaining("Duplicate tool echo");
        assertThatThrownBy(() -> new ToolRegistry(List.of(new EchoTool()), List.of(), Map.of("echo", ECHO)::get))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // --- validation ------------------------------------------------------------------------------------------

    @Test
    void validArgumentsReachTheToolAndTheResultIsCompactJson() {
        ToolResult result = echo().execute("echo",
                json("{\"account\": \"icloud\", \"limit\": 25, \"day\": \"2026-03-01\", \"flag\": true}"));

        assertThat(result.error()).isFalse();
        assertThat(result.content())
                .isEqualTo("{\"account\":\"icloud\",\"limit\":25,\"day\":\"2026-03-01\",\"flag\":true}");
    }

    @Test
    void nullValuesAreOmittedArguments() {
        ToolResult result = echo().execute("echo", json("{\"day\": \"2026-03-01\", \"limit\": null}"));

        assertThat(result.error()).isFalse();
        assertThat(json(result.content()).get("limit").isNull()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{}|missing required argument day",
        "{\"day\": null}|missing required argument day",
        "{\"day\": \"2026-03-01\", \"other\": 1}|unknown argument; allowed: account, limit, day, flag, mode",
        "{\"day\": \"01/03/2026\"}|day must be a date YYYY-MM-DD",
        "{\"day\": \"2026-02-30\"}|day must be a date YYYY-MM-DD",
        "{\"day\": 20260301}|day must be a string",
        "{\"day\": \"2026-03-01\\u0000\"}|day must not contain control characters",
        "{\"day\": \"2026-03-01\", \"mode\": \"a\\u001b\"}|mode must not contain control characters",
        "{\"day\": \"2026-03-01\", \"account\": \"work\"}|account must be one of [\"gmail\",\"icloud\"]",
        "{\"day\": \"2026-03-01\", \"mode\": \"c\"}|mode must be one of [\"a\",\"b\"]",
        "{\"day\": \"2026-03-01\", \"limit\": 0}|limit must be at least 1",
        "{\"day\": \"2026-03-01\", \"limit\": 26}|limit must be at most 25",
        "{\"day\": \"2026-03-01\", \"limit\": 2.5}|limit must be an integer",
        "{\"day\": \"2026-03-01\", \"limit\": \"5\"}|limit must be an integer",
        "{\"day\": \"2026-03-01\", \"flag\": \"yes\"}|flag must be a boolean",
        "[]|arguments must be a JSON object"
    })
    void invalidArgumentsAreRejectedBeforeTheToolRuns(String testCase) {
        String[] parts = testCase.split("\\|");

        ToolResult result = echo().execute("echo", json(parts[0]));

        assertThat(result.error()).isTrue();
        assertThat(result.content()).isEqualTo("Invalid arguments: " + parts[1] + ".");
    }

    @Test
    void missingInputIsAnEmptyObject() {
        assertThat(echo().execute("echo", null).content()).isEqualTo("Invalid arguments: missing required argument day.");
    }

    @Test
    void anUnknownToolIsAnError() {
        assertThat(echo().execute("send_email", json("{}"))).isEqualTo(new ToolResult("Unknown tool.", true));
        assertThat(echo().execute(null, json("{}")).error()).isTrue();
    }

    // --- errors ----------------------------------------------------------------------------------------------

    @Test
    void aToolExceptionMessageGoesBackToTheModel() {
        MailTool missing = tool(arguments -> {
            throw new ToolException("No email with that id.");
        });

        assertThat(registry(missing, ECHO).execute("echo", json("{\"day\": \"2026-03-01\"}")))
                .isEqualTo(new ToolResult("No email with that id.", true));
    }

    @Test
    void anUnexpectedFailureIsGenericAndRevealsNothing() {
        MailTool broken = tool(arguments -> {
            throw new IllegalStateException("connection to db.internal:5432 refused; body: secret text");
        });

        ToolResult result = registry(broken, ECHO).execute("echo", json("{\"day\": \"2026-03-01\"}"));

        assertThat(result).isEqualTo(new ToolResult(ToolRegistry.FAILED, true));
        assertThat(result.content()).doesNotContain("db.internal", "secret", "Exception");
    }

    private static MailTool tool(java.util.function.Function<ToolArguments, JsonNode> body) {
        return new MailTool() {
            @Override
            public String name() {
                return "echo";
            }

            @Override
            public JsonNode execute(ToolArguments arguments) {
                return body.apply(arguments);
            }
        };
    }
}
