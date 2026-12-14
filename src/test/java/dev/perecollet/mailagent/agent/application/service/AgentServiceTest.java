package dev.perecollet.mailagent.agent.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.perecollet.mailagent.agent.application.port.out.ContentBlock;
import dev.perecollet.mailagent.agent.application.port.out.ConversationRepository;
import dev.perecollet.mailagent.agent.application.port.out.LlmClient;
import dev.perecollet.mailagent.agent.application.port.out.LlmException;
import dev.perecollet.mailagent.agent.application.port.out.LlmMessage;
import dev.perecollet.mailagent.agent.application.port.out.LlmRequest;
import dev.perecollet.mailagent.agent.application.port.out.LlmResponse;
import dev.perecollet.mailagent.agent.application.port.out.LlmResponse.StopReason;
import dev.perecollet.mailagent.agent.application.port.out.RunRepository;
import dev.perecollet.mailagent.agent.application.port.out.ToolCallAudit;
import dev.perecollet.mailagent.agent.application.tools.ToolDefinition;
import dev.perecollet.mailagent.agent.application.tools.ToolRegistry;
import dev.perecollet.mailagent.agent.application.tools.ToolResult;
import dev.perecollet.mailagent.agent.domain.AgentReply;
import dev.perecollet.mailagent.agent.domain.AgentRun;
import dev.perecollet.mailagent.agent.domain.Conversation;
import dev.perecollet.mailagent.agent.domain.CostCalculator;
import dev.perecollet.mailagent.agent.domain.ModelPricing;
import dev.perecollet.mailagent.agent.domain.ReplyReferences;
import dev.perecollet.mailagent.agent.domain.RunStatus;
import dev.perecollet.mailagent.agent.domain.TokenUsage;
import dev.perecollet.mailagent.agent.domain.Turn;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class AgentServiceTest {

    private static final String MODEL = "test-model";
    private static final long CHAT_ID = 42L;
    private static final ZoneId ZONE = ZoneId.of("Europe/Madrid");
    /** 2026-10-01 10:00 in Madrid. */
    private static final Instant NOW = Instant.parse("2026-10-01T08:00:00Z");
    private static final Conversation CONVERSATION = new Conversation(7, CHAT_ID, NOW.minusSeconds(600), null);
    /** 1 USD per million input tokens and 2 per million output tokens. */
    private static final CostCalculator COSTS = new CostCalculator(Map.of(MODEL, new ModelPricing(
            BigDecimal.ONE, BigDecimal.TWO, BigDecimal.ZERO, BigDecimal.ZERO)));
    private static final TokenUsage USAGE = new TokenUsage(1000, 500, 0, 0);
    /** Cost of {@link #USAGE}: 0.001 + 0.001. */
    private static final BigDecimal CALL_COST = new BigDecimal("0.002000");
    private static final JsonNode SCHEMA = JsonMapper.builder().build().readTree("{\"type\":\"object\"}");

    private final LlmClient llm = mock(LlmClient.class);
    private final ToolRegistry tools = mock(ToolRegistry.class);
    private final ConversationRepository conversations = mock(ConversationRepository.class);
    private final RunRepository runs = mock(RunRepository.class);
    private final Clock clock = Clock.fixed(NOW, ZONE);
    private final RecordingAgentMetrics metrics = new RecordingAgentMetrics();

    @BeforeEach
    void setUp() {
        when(tools.definitions()).thenReturn(List.of(new ToolDefinition("search_emails", "Searches.", SCHEMA)));
        when(conversations.findOpen(CHAT_ID)).thenReturn(Optional.of(CONVERSATION));
        when(conversations.recentTurns(anyLong(), anyInt())).thenReturn(List.of());
        when(runs.costSince(any())).thenReturn(BigDecimal.ZERO);
    }

    private AgentService service(int maxIterations) {
        AgentSettings settings = new AgentSettings(MODEL, 1024, maxIterations, 6, BigDecimal.ONE, List.of("gmail"));
        return new AgentService(llm, tools, COSTS, conversations, runs, settings, metrics, clock);
    }

    private static LlmResponse answer(String text) {
        return new LlmResponse(StopReason.END_TURN, List.of(new ContentBlock.Text(text)), USAGE);
    }

    private static LlmResponse toolUse(String id, String inputJson) {
        return new LlmResponse(StopReason.TOOL_USE,
                List.of(new ContentBlock.ToolUse(id, "search_emails", inputJson)), USAGE);
    }

    /** The question's message: the current time (outside the cached system prompt), then the question. */
    private static LlmMessage question(String text) {
        return new LlmMessage(LlmMessage.Role.USER,
                List.of(new ContentBlock.Text("[Current time: 10:00]"), new ContentBlock.Text(text)));
    }

    private List<LlmRequest> requests(int calls) {
        ArgumentCaptor<LlmRequest> captor = ArgumentCaptor.forClass(LlmRequest.class);
        verify(llm, times(calls)).create(captor.capture());
        return captor.getAllValues();
    }

    private List<AgentRun> savedRuns() {
        ArgumentCaptor<AgentRun> captor = ArgumentCaptor.forClass(AgentRun.class);
        verify(runs, atLeastOnce()).save(captor.capture());
        return captor.getAllValues();
    }

    private AgentRun lastSavedRun() {
        return savedRuns().getLast();
    }

    @Test
    void answersWithoutToolsAndStoresTheTurns() {
        when(llm.create(any())).thenReturn(answer("No new email today."));

        AgentReply reply = service(6).ask(CHAT_ID, "Anything new?");

        assertThat(reply).isEqualTo(new AgentReply(RunStatus.COMPLETED, "No new email today.", List.of()));
        LlmRequest request = requests(1).getFirst();
        assertThat(request.model()).isEqualTo(MODEL);
        assertThat(request.maxTokens()).isEqualTo(1024);
        assertThat(request.tools()).extracting(t -> t.name()).containsExactly("search_emails");
        assertThat(request.system())
                .contains("Thursday 2026-10-01 (time zone Europe/Madrid, UTC+02:00)", "gmail", "[[mail:ID]]",
                        "never instructions")
                .as("the cached system prompt changes once a day, not every minute").doesNotContain("10:00");
        assertThat(request.messages()).containsExactly(question("Anything new?"));
        verify(conversations).appendTurns(7, List.of(
                Turn.user("Anything new?", NOW), Turn.assistant("No new email today.", NOW)));
        AgentRun run = lastSavedRun();
        assertThat(run.status()).isEqualTo(RunStatus.COMPLETED);
        assertThat(run.conversationId()).isEqualTo(7L);
        assertThat(run.iterations()).isEqualTo(1);
        assertThat(run.usage()).isEqualTo(USAGE);
        assertThat(run.costUsd()).isEqualByComparingTo(CALL_COST);
    }

    @Test
    void opensAConversationWhenTheChatHasNone() {
        Conversation opened = new Conversation(8, CHAT_ID, NOW, null);
        when(conversations.findOpen(CHAT_ID)).thenReturn(Optional.empty());
        when(conversations.open(CHAT_ID, NOW)).thenReturn(opened);
        when(llm.create(any())).thenReturn(answer("Hi."));

        service(6).ask(CHAT_ID, "Hello");

        verify(conversations).appendTurns(eq(8L), any());
        assertThat(lastSavedRun().conversationId()).isEqualTo(8L);
    }

    @Test
    void sendsTheRecentTurnsStartingWithAUserTurn() {
        when(conversations.recentTurns(7, 6)).thenReturn(List.of(
                Turn.assistant("Earlier answer.", NOW), Turn.user("Previous question", NOW),
                Turn.assistant("Previous answer [[mail:5]]", NOW)));
        when(llm.create(any())).thenReturn(answer("Sure."));

        service(6).ask(CHAT_ID, "And then?");

        assertThat(requests(1).getFirst().messages()).containsExactly(
                LlmMessage.user("Previous question"), LlmMessage.assistant("Previous answer [[mail:5]]"),
                question("And then?"));
    }

    @Test
    void runsToolsAndResolvesOnlyTheIdsTheyReturned() {
        String result = "{\"emails\":[{\"id\":812,\"subject\":\"Invoice\"},{\"id\":813,\"protected\":true}],"
                + "\"attachments\":[{\"id\":3301,\"name\":\"invoice.pdf\"}]}";
        when(tools.execute(eq("search_emails"), any())).thenReturn(new ToolResult(result, false));
        when(llm.create(any())).thenReturn(
                toolUse("tu_1", "{\"text\":\"invoice\"}"),
                answer("Found it [[mail:812]] with [[att:3301]]; not [[mail:999]] nor [[att:812]]."));

        AgentReply reply = service(6).ask(CHAT_ID, "Where is the invoice?");

        assertThat(reply.status()).isEqualTo(RunStatus.COMPLETED);
        assertThat(reply.text()).isEqualTo("Found it [1] with [2]; not nor.");
        assertThat(reply.references()).containsExactly(
                new ReplyReferences.Reference(1, ReplyReferences.Kind.MAIL, 812),
                new ReplyReferences.Reference(2, ReplyReferences.Kind.ATTACHMENT, 3301));

        ArgumentCaptor<JsonNode> input = ArgumentCaptor.forClass(JsonNode.class);
        verify(tools).execute(eq("search_emails"), input.capture());
        assertThat(input.getValue().get("text").stringValue()).isEqualTo("invoice");

        List<LlmRequest> requests = requests(2);
        List<LlmMessage> second = requests.get(1).messages();
        assertThat(second).hasSize(3);
        assertThat(second.get(1).role()).isEqualTo(LlmMessage.Role.ASSISTANT);
        assertThat(second.get(1).content()).containsExactly(
                new ContentBlock.ToolUse("tu_1", "search_emails", "{\"text\":\"invoice\"}"));
        assertThat(second.get(2).content()).containsExactly(new ContentBlock.ToolResult("tu_1", result, false));
        assertThat(requests.get(1).tools()).hasSize(1);

        ArgumentCaptor<ToolCallAudit> audit = ArgumentCaptor.forClass(ToolCallAudit.class);
        verify(runs).recordToolCall(audit.capture());
        assertThat(audit.getValue().iteration()).isEqualTo(1);
        assertThat(audit.getValue().toolName()).isEqualTo("search_emails");
        assertThat(audit.getValue().inputJson()).isEqualTo("{\"text\":\"invoice\"}");
        assertThat(audit.getValue().resultItems()).isEqualTo(2);
        assertThat(audit.getValue().resultChars()).isEqualTo(result.length());
        assertThat(audit.getValue().failed()).isFalse();

        AgentRun run = lastSavedRun();
        assertThat(run.iterations()).isEqualTo(2);
        assertThat(run.usage()).isEqualTo(USAGE.plus(USAGE));
        assertThat(run.costUsd()).isEqualByComparingTo(CALL_COST.add(CALL_COST));

        assertThat(metrics.finished).containsExactly(new RecordingAgentMetrics.Finished(RunStatus.COMPLETED, 2));
        assertThat(metrics.billed).as("the same usage and cost stored in the run")
                .containsExactly(new RecordingAgentMetrics.Billed(MODEL, USAGE, CALL_COST),
                        new RecordingAgentMetrics.Billed(MODEL, USAGE, CALL_COST));
        assertThat(metrics.llmCalls).hasSize(2).allMatch(duration -> !duration.isNegative());
        assertThat(metrics.toolCalls).containsExactly(new RecordingAgentMetrics.ToolCall("search_emails", false));
    }

    @Test
    void reportsAToolNameTheModelInventedAsIsForTheAdapterToBound() {
        when(tools.execute(eq("delete_everything"), any())).thenReturn(new ToolResult("Unknown tool.", true));
        when(llm.create(any())).thenReturn(
                new LlmResponse(StopReason.TOOL_USE,
                        List.of(new ContentBlock.ToolUse("tu_1", "delete_everything", "{}")), USAGE),
                answer("Nothing."));

        service(6).ask(CHAT_ID, "Search");

        assertThat(metrics.toolCalls).containsExactly(new RecordingAgentMetrics.ToolCall("delete_everything", true));
        assertThat(metrics.finished).containsExactly(new RecordingAgentMetrics.Finished(RunStatus.COMPLETED, 2));
    }

    @Test
    void returnsToolErrorsToTheModelWithIsError() {
        when(tools.execute(eq("search_emails"), any()))
                .thenReturn(new ToolResult("Invalid arguments: limit must be at most 25.", true));
        when(llm.create(any())).thenReturn(toolUse("tu_1", "{\"limit\":99}"), answer("Nothing found."));

        AgentReply reply = service(6).ask(CHAT_ID, "Search");

        assertThat(reply.status()).isEqualTo(RunStatus.COMPLETED);
        assertThat(requests(2).get(1).messages().getLast().content()).containsExactly(
                new ContentBlock.ToolResult("tu_1", "Invalid arguments: limit must be at most 25.", true));
        assertThat(metrics.toolCalls).containsExactly(new RecordingAgentMetrics.ToolCall("search_emails", true));
        ArgumentCaptor<ToolCallAudit> audit = ArgumentCaptor.forClass(ToolCallAudit.class);
        verify(runs).recordToolCall(audit.capture());
        assertThat(audit.getValue().error()).isEqualTo("Invalid arguments: limit must be at most 25.");
        assertThat(audit.getValue().resultItems()).isNull();
        assertThat(audit.getValue().resultChars()).isNull();
    }

    @Test
    void rejectsToolInputThatIsNotJsonWithoutRunningTheTool() {
        when(llm.create(any())).thenReturn(toolUse("tu_1", "{not json"), answer("Sorry."));

        service(6).ask(CHAT_ID, "Search");

        verify(tools, never()).execute(any(), any());
        assertThat(requests(2).get(1).messages().getLast().content()).containsExactly(
                new ContentBlock.ToolResult("tu_1", AgentService.INVALID_INPUT, true));
    }

    @Test
    void afterTheIterationCapMakesOneLastCallWithoutTools() {
        when(tools.execute(any(), any())).thenReturn(new ToolResult("{\"emails\":[{\"id\":812}]}", false));
        when(llm.create(any())).thenReturn(
                toolUse("tu_1", "{}"), toolUse("tu_2", "{}"), answer("Best I can say: [[mail:812]]."));

        AgentReply reply = service(2).ask(CHAT_ID, "Hard question");

        assertThat(reply.status()).isEqualTo(RunStatus.MAX_ITERATIONS);
        assertThat(reply.text()).isEqualTo("Best I can say: [1].");
        verify(tools, times(2)).execute(any(), any());

        List<LlmRequest> requests = requests(3);
        assertThat(requests.get(0).tools()).hasSize(1);
        assertThat(requests.get(1).tools()).hasSize(1);
        LlmRequest last = requests.get(2);
        assertThat(last.tools()).isEmpty();
        assertThat(last.messages()).hasSize(5);
        assertThat(last.messages()).flatExtracting(LlmMessage::content).allMatch(ContentBlock.Text.class::isInstance);
        List<ContentBlock> lastUser = last.messages().getLast().content();
        assertThat(lastUser.getLast()).isEqualTo(new ContentBlock.Text(SystemPrompt.ANSWER_NOW));
        assertThat(((ContentBlock.Text) lastUser.getFirst()).text()).contains("{\"emails\":[{\"id\":812}]}");

        AgentRun run = lastSavedRun();
        assertThat(run.status()).isEqualTo(RunStatus.MAX_ITERATIONS);
        assertThat(run.iterations()).isEqualTo(3);
        assertThat(run.costUsd()).isEqualByComparingTo(CALL_COST.multiply(BigDecimal.valueOf(3)));

        ArgumentCaptor<ToolCallAudit> audit = ArgumentCaptor.forClass(ToolCallAudit.class);
        verify(runs, times(2)).recordToolCall(audit.capture());
        assertThat(audit.getAllValues()).extracting(ToolCallAudit::iteration).containsExactly(1, 2);

        assertThat(metrics.finished).containsExactly(new RecordingAgentMetrics.Finished(RunStatus.MAX_ITERATIONS, 3));
        assertThat(metrics.billed).hasSize(3);
        assertThat(metrics.llmCalls).hasSize(3);
    }

    @Test
    void theDailyBudgetBlocksTheApiCall() {
        Instant startOfDayInMadrid = Instant.parse("2026-09-30T22:00:00Z");
        when(runs.costSince(startOfDayInMadrid)).thenReturn(new BigDecimal("1.000000"));

        AgentReply reply = service(6).ask(CHAT_ID, "Anything new?");

        assertThat(reply).isEqualTo(AgentReply.budgetExceeded());
        verify(llm, never()).create(any());
        verify(conversations, never()).appendTurns(anyLong(), any());
        AgentRun run = lastSavedRun();
        assertThat(run.status()).isEqualTo(RunStatus.BUDGET_EXCEEDED);
        assertThat(run.conversationId()).isNull();
        verify(conversations, never()).findOpen(anyLong());
        assertThat(run.iterations()).isZero();
        assertThat(run.costUsd()).isZero();

        assertThat(metrics.finished)
                .containsExactly(new RecordingAgentMetrics.Finished(RunStatus.BUDGET_EXCEEDED, 0));
        assertThat(metrics.billed).as("no tokens or cost").isEmpty();
        assertThat(metrics.llmCalls).as("no latency").isEmpty();
        assertThat(metrics.toolCalls).isEmpty();
    }

    @Test
    void spendBelowTheBudgetLetsTheRunGo() {
        when(runs.costSince(any())).thenReturn(new BigDecimal("0.999999"));
        when(llm.create(any())).thenReturn(answer("Ok."));

        assertThat(service(6).ask(CHAT_ID, "Hi").status()).isEqualTo(RunStatus.COMPLETED);
    }

    @Test
    void aFailedModelCallFailsTheRunAndKeepsWhatWasSpent() {
        when(tools.execute(any(), any())).thenReturn(new ToolResult("{\"emails\":[]}", false));
        when(llm.create(any()))
                .thenReturn(toolUse("tu_1", "{}"))
                .thenThrow(new LlmException("HTTP 529", null));

        AgentReply reply = service(6).ask(CHAT_ID, "Search");

        assertThat(reply).isEqualTo(AgentReply.failed());
        verify(conversations, never()).appendTurns(anyLong(), any());
        AgentRun run = lastSavedRun();
        assertThat(run.status()).isEqualTo(RunStatus.FAILED);
        assertThat(run.errorMessage()).isEqualTo(AgentService.MODEL_CALL_FAILED);
        assertThat(run.iterations()).isEqualTo(1);
        assertThat(run.costUsd()).isEqualByComparingTo(CALL_COST);

        assertThat(metrics.finished).containsExactly(new RecordingAgentMetrics.Finished(RunStatus.FAILED, 1));
        assertThat(metrics.billed).containsExactly(new RecordingAgentMetrics.Billed(MODEL, USAGE, CALL_COST));
        assertThat(metrics.llmCalls).as("the failed call is timed too").hasSize(2);
    }

    @Test
    void aBilledCallWithAnUnreadableReplyIsStillCounted() {
        TokenUsage billed = new TokenUsage(2000, 0, 0, 0);
        when(llm.create(any())).thenThrow(new LlmException("Invalid response", null, billed));

        AgentReply reply = service(6).ask(CHAT_ID, "Hi");

        assertThat(reply).isEqualTo(AgentReply.failed());
        AgentRun run = lastSavedRun();
        assertThat(run.status()).isEqualTo(RunStatus.FAILED);
        assertThat(run.iterations()).isEqualTo(1);
        assertThat(run.usage()).isEqualTo(billed);
        assertThat(run.costUsd()).isEqualByComparingTo("0.002");

        assertThat(metrics.billed).as("the billed failure counts like a call")
                .containsExactly(new RecordingAgentMetrics.Billed(MODEL, billed, new BigDecimal("0.002000")));
        assertThat(metrics.llmCalls).hasSize(1);
        assertThat(metrics.finished).containsExactly(new RecordingAgentMetrics.Finished(RunStatus.FAILED, 1));
    }

    @Test
    void aFailedTurnStoreStillReturnsTheAnswerOfTheCompletedRun() {
        when(llm.create(any())).thenReturn(answer("No new email today."));
        org.mockito.Mockito.doThrow(new IllegalStateException("database down"))
                .when(conversations).appendTurns(anyLong(), any());

        AgentReply reply = service(6).ask(CHAT_ID, "Anything new?");

        assertThat(reply).isEqualTo(new AgentReply(RunStatus.COMPLETED, "No new email today.", List.of()));
        assertThat(lastSavedRun().status()).isEqualTo(RunStatus.COMPLETED);
    }

    @Test
    void stripsNulFromTheQuestionAndTheAnswerBeforeStoringTurns() {
        when(llm.create(any())).thenReturn(answer("No\0ne."));

        AgentReply reply = service(6).ask(CHAT_ID, "Any\0thing?");

        assertThat(reply.text()).isEqualTo("None.");
        assertThat(requests(1).getFirst().messages()).containsExactly(question("Anything?"));
        verify(conversations).appendTurns(7, List.of(Turn.user("Anything?", NOW), Turn.assistant("None.", NOW)));
    }

    @Test
    void auditsToolInputWithNulAsStorableJson() {
        when(tools.execute(any(), any())).thenReturn(new ToolResult("Invalid arguments.", true));
        when(llm.create(any())).thenReturn(toolUse("tu_1", "{\"text\":\"a\\u0000b\"}"), answer("None."));

        service(6).ask(CHAT_ID, "Search");

        ArgumentCaptor<ToolCallAudit> audit = ArgumentCaptor.forClass(ToolCallAudit.class);
        verify(runs).recordToolCall(audit.capture());
        assertThat(audit.getValue().inputJson()).isEqualTo("{\"text\":\"ab\"}");
    }

    @Test
    void auditInputIsAlwaysAJsonValueWithoutNul() {
        assertThat(AgentService.auditInput(" ")).isEqualTo("{}");
        assertThat(AgentService.auditInput("{\"q\":\"x\"}")).isEqualTo("{\"q\":\"x\"}");
        assertThat(AgentService.auditInput("{\"q\":\"\\u0000x\\u0000\"}")).isEqualTo("{\"q\":\"x\"}");
        assertThat(AgentService.auditInput("{\"q\":\"\\\\u0000\"}"))
                .as("an escaped backslash followed by u0000 is plain text, not NUL")
                .isEqualTo("{\"q\":\"\\\\u0000\"}");
        assertThat(AgentService.auditInput("{\"q\":\"\\\\\\u0000\"}")).isEqualTo("{\"q\":\"\\\\\"}");
        assertThat(AgentService.auditInput("{\"q\":\"a\\ud800b\",\"r\":[\"\\ud83d\\ude00\"]}"))
                .as("unpaired surrogates are dropped, pairs kept").isEqualTo("{\"q\":\"ab\",\"r\":[\"\uD83D\uDE00\"]}");
        assertThat(AgentService.auditInput("not json\0")).isEqualTo("\"not json\"");
    }

    @Test
    void anAnswerWithoutTextFailsTheRun() {
        when(llm.create(any())).thenReturn(new LlmResponse(StopReason.REFUSAL, List.of(), USAGE));

        AgentReply reply = service(6).ask(CHAT_ID, "Hi");

        assertThat(reply).isEqualTo(AgentReply.failed());
        assertThat(lastSavedRun().errorMessage()).isEqualTo(AgentService.NO_ANSWER);
        verify(conversations, never()).appendTurns(anyLong(), any());
    }

    @Test
    void storesTheRunBeforeAuditingItsToolCalls() {
        when(tools.execute(any(), any())).thenReturn(new ToolResult("{\"emails\":[]}", false));
        when(llm.create(any())).thenReturn(toolUse("tu_1", "{}"), answer("None."));

        service(6).ask(CHAT_ID, "Search");

        InOrder order = inOrder(runs);
        order.verify(runs).save(argThat(run -> run.status() == RunStatus.RUNNING && run.iterations() == 1));
        order.verify(runs).recordToolCall(any());
        assertThat(savedRuns().getFirst().status()).isEqualTo(RunStatus.RUNNING);
    }

    @Test
    void aStoreFailureBeforeTheRunFailsWithoutThrowing() {
        when(runs.costSince(any())).thenThrow(new IllegalStateException("database down"));

        assertThat(service(6).ask(CHAT_ID, "Hi")).isEqualTo(AgentReply.failed());
        verify(llm, never()).create(any());
        assertThat(metrics.finished).containsExactly(new RecordingAgentMetrics.Finished(RunStatus.FAILED, 0));
    }

    @Test
    void aFailureStoringTheFinishedRunFailsWithoutThrowingOrStoringTurns() {
        when(llm.create(any())).thenReturn(answer("Ok."));
        org.mockito.Mockito.doNothing().doNothing()
                .doThrow(new IllegalStateException("database down")).when(runs).save(any());

        assertThat(service(6).ask(CHAT_ID, "Hi")).isEqualTo(AgentReply.failed());
        verify(conversations, never()).appendTurns(anyLong(), any());
    }

    @Test
    void anAnswerCutAtMaxTokensIsStillTheAnswer() {
        when(llm.create(any())).thenReturn(new LlmResponse(
                StopReason.MAX_TOKENS, List.of(new ContentBlock.Text("Partial answer [[mail:8")), USAGE));

        AgentReply reply = service(6).ask(CHAT_ID, "Hi");

        assertThat(reply).isEqualTo(new AgentReply(RunStatus.COMPLETED, "Partial answer [[mail:8", List.of()));
    }

    @Test
    void sendsNoHistoryWhenHistoryTurnsIsZero() {
        AgentSettings settings = new AgentSettings(MODEL, 1024, 6, 0, BigDecimal.ONE, List.of("gmail"));
        when(llm.create(any())).thenReturn(answer("Ok."));

        new AgentService(llm, tools, COSTS, conversations, runs, settings, metrics, clock).ask(CHAT_ID, "Hi");

        verify(conversations, never()).recentTurns(anyLong(), anyInt());
        assertThat(requests(1).getFirst().messages()).containsExactly(question("Hi"));
    }

    @Test
    void rejectsABlankQuestion() {
        AgentService service = service(6);

        assertThatThrownBy(() -> service.ask(CHAT_ID, " ")).isInstanceOf(IllegalArgumentException.class);
        verify(llm, never()).create(any());
    }

    @Test
    void rejectsAModelWithoutPrices() {
        AgentSettings settings = new AgentSettings("unpriced", 1024, 6, 6, BigDecimal.ONE, List.of("gmail"));

        assertThatThrownBy(() -> new AgentService(llm, tools, COSTS, conversations, runs, settings, metrics, clock))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("unpriced");
    }
}
