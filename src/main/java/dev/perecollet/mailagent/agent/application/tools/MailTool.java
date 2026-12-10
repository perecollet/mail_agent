package dev.perecollet.mailagent.agent.application.tools;

import tools.jackson.databind.JsonNode;

/**
 * One agent tool (design §7). Its definition is {@code agent/tools/<name>.json}; {@link ToolRegistry} validates the
 * arguments against that schema before calling {@link #execute}, so implementations only map them to a query.
 *
 * <p>Every tool only reads the email index: no tool writes anything (design §10).
 */
public interface MailTool {

    /** The tool name the model calls, equal to the {@code name} of its JSON definition. */
    String name();

    /**
     * Runs the tool.
     *
     * @param arguments arguments already validated against the tool's schema
     * @return the compact JSON result of design §7.1
     * @throws ToolException with a message for the model when the request cannot be answered
     */
    JsonNode execute(ToolArguments arguments);
}
