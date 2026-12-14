package dev.perecollet.mailagent.agent.application.service;

import dev.perecollet.mailagent.agent.application.port.out.AgentMetrics;
import dev.perecollet.mailagent.agent.domain.RunStatus;
import dev.perecollet.mailagent.agent.domain.TokenUsage;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/** In-memory {@link AgentMetrics} that records every call, for the service tests. */
final class RecordingAgentMetrics implements AgentMetrics {

    record Finished(RunStatus status, int calls) {
    }

    record Billed(String model, TokenUsage usage, BigDecimal costUsd) {
    }

    record ToolCall(String tool, boolean error) {
    }

    final List<Finished> finished = new ArrayList<>();
    final List<Billed> billed = new ArrayList<>();
    final List<Duration> llmCalls = new ArrayList<>();
    final List<ToolCall> toolCalls = new ArrayList<>();

    @Override
    public void runFinished(RunStatus status, int calls) {
        finished.add(new Finished(status, calls));
    }

    @Override
    public void tokensBilled(String model, TokenUsage usage, BigDecimal costUsd) {
        billed.add(new Billed(model, usage, costUsd));
    }

    @Override
    public void llmCall(String model, Duration duration) {
        llmCalls.add(duration);
    }

    @Override
    public void toolCall(String tool, boolean error) {
        toolCalls.add(new ToolCall(tool, error));
    }
}
