package dev.perecollet.mailagent.sync.adapter.out.imap;

import java.util.Properties;

/**
 * Violates: builds session properties outside AngusMailServerReader. Lives in the real imap package because the
 * rule is keyed on it; production scans exclude test classes. Never executed.
 */
class ImapDebugFixture {
    Properties debugOn() {
        Properties properties = new Properties();
        properties.setProperty("mail.debug", "true");
        return properties;
    }
}
