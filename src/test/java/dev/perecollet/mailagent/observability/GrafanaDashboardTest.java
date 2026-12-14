package dev.perecollet.mailagent.observability;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Checks that the Grafana dashboard in {@code docs/grafana} imports without prompts and only queries metrics that
 * the app exports, as listed in the metric tables of {@code docs/design.md} §14.
 */
class GrafanaDashboardTest {

    private static final Path DASHBOARD = Path.of("docs/grafana/mail-agent.json");
    private static final Path DESIGN = Path.of("docs/design.md");
    private static final Pattern METRIC = Pattern.compile("mailagent_[a-z_]+");

    private static final Set<String> HISTOGRAM = Set.of("_bucket", "_count", "_sum", "_max");
    private static final Set<String> SUMMARY = Set.of("_count", "_sum", "_max");
    private static final Set<String> PLAIN = Set.of("");

    /** Exported base names and the suffixes Prometheus adds to them (contract with #104 and #105). */
    private static final Map<String, Set<String>> EXPORTED = Map.ofEntries(
            Map.entry("mailagent_sync_duration_seconds", HISTOGRAM),
            Map.entry("mailagent_sync_messages_fetched_total", PLAIN),
            Map.entry("mailagent_sync_errors_total", PLAIN),
            Map.entry("mailagent_sync_last_success_seconds", PLAIN),
            Map.entry("mailagent_sync_reconcile_deleted_total", PLAIN),
            Map.entry("mailagent_agent_requests_total", PLAIN),
            Map.entry("mailagent_agent_tokens_total", PLAIN),
            Map.entry("mailagent_agent_cost_usd_total", PLAIN),
            Map.entry("mailagent_agent_iterations", SUMMARY),
            Map.entry("mailagent_agent_tool_calls_total", PLAIN),
            Map.entry("mailagent_agent_llm_latency_seconds", HISTOGRAM),
            Map.entry("mailagent_agent_budget_remaining_usd", PLAIN),
            Map.entry("mailagent_telegram_updates_total", PLAIN));

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static String raw;
    private static JsonNode dashboard;

    @BeforeAll
    static void load() throws IOException {
        raw = Files.readString(DASHBOARD);
        dashboard = JSON.readTree(raw);
    }

    @Test
    void isImportableWithoutDatasourcePrompts() {
        assertThat(dashboard.isObject()).isTrue();
        assertThat(raw).doesNotContain("${DS_");
        assertThat(dashboard.has("__inputs")).isFalse();
        assertThat(dashboard.path("uid").asString()).isEqualTo("mail-agent");
    }

    @Test
    void everyDatasourceIsThePrometheusUid() {
        List<JsonNode> datasources = dashboard.findValues("datasource");

        assertThat(datasources).isNotEmpty();
        assertThat(datasources)
                .filteredOn(ds -> !"grafana".equals(ds.path("type").asString()))
                .allSatisfy(ds -> {
                    assertThat(ds.path("type").asString()).isEqualTo("prometheus");
                    assertThat(ds.path("uid").asString()).isEqualTo("prometheus");
                });
    }

    @Test
    void everyPanelAndTargetUsesThePrometheusDatasource() {
        for (JsonNode panel : panels()) {
            if ("row".equals(panel.path("type").asString())) {
                continue;
            }
            assertThat(panel.path("datasource").path("uid").asString()).as(title(panel)).isEqualTo("prometheus");
            assertThat(panel.path("targets").isEmpty()).as(title(panel)).isFalse();
            for (JsonNode target : panel.path("targets")) {
                assertThat(target.path("datasource").path("uid").asString()).as(title(panel)).isEqualTo("prometheus");
            }
        }
    }

    @Test
    void panelIdsAreUnique() {
        List<Integer> ids = panels().stream().map(panel -> panel.path("id").asInt()).toList();

        assertThat(ids).doesNotHaveDuplicates().doesNotContain(0);
    }

    @Test
    void hasTheExpectedRows() {
        List<String> rows = panels().stream()
                .filter(panel -> "row".equals(panel.path("type").asString()))
                .map(GrafanaDashboardTest::title)
                .toList();

        assertThat(rows).containsExactly("Sync", "Agent", "Telegram", "JVM");
    }

    @Test
    void queriesOnlyExportedMetrics() {
        Set<String> referenced = referencedMetrics();

        assertThat(referenced).isNotEmpty();
        assertThat(referenced).allSatisfy(name -> assertThat(isExported(name)).as(name).isTrue());
    }

    @Test
    void everyQueriedMetricIsInTheDesignMetricTables() throws IOException {
        Set<String> tableRows = Files.readAllLines(DESIGN).stream()
                .filter(line -> line.startsWith("|"))
                .collect(Collectors.toSet());

        Set<String> missing = new TreeSet<>();
        for (String name : referencedMetrics()) {
            String base = baseName(name);
            if (tableRows.stream().noneMatch(row -> row.contains("`" + base))) {
                missing.add(base);
            }
        }

        assertThat(missing).as("metrics missing from the docs/design.md §14 tables").isEmpty();
    }

    private static List<JsonNode> panels() {
        List<JsonNode> panels = new ArrayList<>();
        for (JsonNode panel : dashboard.path("panels")) {
            panels.add(panel);
            panel.path("panels").forEach(panels::add);
        }
        return panels;
    }

    private static String title(JsonNode panel) {
        return panel.path("title").asString();
    }

    private static Set<String> referencedMetrics() {
        List<String> queries = new ArrayList<>();
        dashboard.findValues("expr").forEach(expr -> queries.add(expr.asString()));
        dashboard.path("templating").path("list").forEach(variable -> queries.add(variable.path("definition").asString()));

        Set<String> names = new HashSet<>();
        for (String query : queries) {
            Matcher matcher = METRIC.matcher(query);
            while (matcher.find()) {
                names.add(matcher.group());
            }
        }
        return names;
    }

    private static boolean isExported(String name) {
        return EXPORTED.entrySet().stream()
                .anyMatch(entry -> entry.getValue().stream().anyMatch(suffix -> name.equals(entry.getKey() + suffix)));
    }

    private static String baseName(String name) {
        return EXPORTED.entrySet().stream()
                .filter(entry -> entry.getValue().stream().anyMatch(suffix -> name.equals(entry.getKey() + suffix)))
                .map(Map.Entry::getKey)
                .findFirst()
                .orElse(name);
    }
}
