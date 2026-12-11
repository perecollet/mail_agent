package dev.perecollet.mailagent.agent.selftestfixture;

import dev.perecollet.mailagent.telegram.application.port.out.AttachmentDownloader;

/** Violates: the agent downloads attachments, which only the bot may do (design §9). */
public class AgentUsingAttachmentDownloader {
    AttachmentDownloader downloader;
}
