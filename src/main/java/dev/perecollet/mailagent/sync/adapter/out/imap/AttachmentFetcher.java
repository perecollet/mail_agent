package dev.perecollet.mailagent.sync.adapter.out.imap;

import dev.perecollet.mailagent.sync.application.port.out.MailServerException;
import dev.perecollet.mailagent.sync.application.port.out.MailServerReader;
import dev.perecollet.mailagent.sync.application.port.out.MailboxSession;
import dev.perecollet.mailagent.sync.domain.FolderRef;
import dev.perecollet.mailagent.sync.domain.FolderRole;
import dev.perecollet.mailagent.sync.domain.MailAccount;
import dev.perecollet.mailagent.sync.domain.MailAccounts;
import dev.perecollet.mailagent.telegram.application.port.out.AttachmentDownloadException;
import dev.perecollet.mailagent.telegram.application.port.out.AttachmentDownloader;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Downloads one attachment for the Telegram bot (design §9) through a read-only {@link MailboxSession}: the folder
 * is opened {@code READ_ONLY}, UIDVALIDITY is checked against the indexed one and the part is fetched with
 * {@code BODY.PEEK}, so the email is never marked as read. One short session per download.
 *
 * <p>Logs carry the account and the exception type only: server replies may echo mailbox content.
 */
public final class AttachmentFetcher implements AttachmentDownloader {

    private static final Logger log = LoggerFactory.getLogger(AttachmentFetcher.class);

    private final MailServerReader reader;
    private final MailAccounts accounts;

    public AttachmentFetcher(MailServerReader reader, MailAccounts accounts) {
        this.reader = Objects.requireNonNull(reader, "reader");
        this.accounts = Objects.requireNonNull(accounts, "accounts");
    }

    @Override
    public Result download(Source source, int maxBytes) {
        Objects.requireNonNull(source, "source");
        Optional<MailAccount> account = accounts.find(source.account());
        if (account.isEmpty()) {
            // the email was indexed from an account that is no longer configured
            return new Gone();
        }
        try (MailboxSession session = reader.open(account.get())) {
            // the role is irrelevant here: the session opens the folder by name only
            Optional<byte[]> content = session.fetchPart(new FolderRef(source.folder(), FolderRole.OTHER),
                    source.uidValidity(), source.uid(), source.partPath(), maxBytes);
            if (content.isEmpty()) {
                return new Gone();
            }
            return content.get().length > maxBytes ? new TooLarge() : new Downloaded(content.get());
        } catch (MailServerException e) {
            log.warn("Attachment download failed for account {}: {}", source.account(), e.getClass().getSimpleName());
            throw new AttachmentDownloadException(
                    "Attachment download failed for account " + source.account());
        }
    }
}
