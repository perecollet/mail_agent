package dev.perecollet.mailagent.agent.application.tools;

import dev.perecollet.mailagent.mail.application.port.in.GetThread;
import dev.perecollet.mailagent.mail.domain.ThreadView;
import java.util.Objects;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** {@code get_thread} (design §7): the conversation of an email, oldest first, each message redacted on its own. */
public final class GetThreadTool implements MailTool {

    static final String NAME = "get_thread";

    private final GetThread getThread;

    public GetThreadTool(GetThread getThread) {
        this.getThread = Objects.requireNonNull(getThread, "getThread");
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public JsonNode execute(ToolArguments arguments) {
        ThreadView thread = getThread.getThread(arguments.longInteger("email_id"))
                .orElseThrow(() -> new ToolException("No email with that id."));
        ObjectNode result = EmailJson.object();
        result.set("messages", EmailJson.views(thread.messages()));
        result.put("truncated", thread.truncated());
        return result;
    }
}
