package dev.perecollet.mailagent.agent.application.tools;

import dev.perecollet.mailagent.mail.application.port.in.GetEmail;
import java.util.Objects;
import tools.jackson.databind.JsonNode;

/** {@code get_email} (design §7): one email with body and attachments, or only id and date if protected. */
public final class GetEmailTool implements MailTool {

    static final String NAME = "get_email";

    private final GetEmail getEmail;

    public GetEmailTool(GetEmail getEmail) {
        this.getEmail = Objects.requireNonNull(getEmail, "getEmail");
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public JsonNode execute(ToolArguments arguments) {
        return getEmail.get(arguments.longInteger("id"))
                .map(EmailJson::view)
                .orElseThrow(() -> new ToolException("No email with that id."));
    }
}
