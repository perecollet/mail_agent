package dev.perecollet.mailagent.sync.adapter.out.imap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.perecollet.mailagent.sync.application.port.out.MailServerException;
import dev.perecollet.mailagent.sync.application.port.out.MailServerReader;
import dev.perecollet.mailagent.sync.application.port.out.MailboxSession;
import dev.perecollet.mailagent.sync.domain.FolderRef;
import dev.perecollet.mailagent.sync.domain.FolderRole;
import dev.perecollet.mailagent.sync.domain.MailAccount;
import dev.perecollet.mailagent.sync.domain.MailAccounts;
import dev.perecollet.mailagent.telegram.application.port.out.AttachmentDownloadException;
import dev.perecollet.mailagent.telegram.application.port.out.AttachmentDownloader.Downloaded;
import dev.perecollet.mailagent.telegram.application.port.out.AttachmentDownloader.Gone;
import dev.perecollet.mailagent.telegram.application.port.out.AttachmentDownloader.Source;
import dev.perecollet.mailagent.telegram.application.port.out.AttachmentDownloader.TooLarge;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class AttachmentFetcherTest {

    private static final MailAccount ACCOUNT = new MailAccount("main", "imap.example.org", 993, true, "user",
            "invented-secret", List.of("me@example.org"), List.of("INBOX"));
    private static final Source SOURCE = new Source("main", "Archive", 7, 42, "2.1");

    private final MailServerReader reader = mock(MailServerReader.class);
    private final MailboxSession session = mock(MailboxSession.class);
    private final AttachmentFetcher fetcher = new AttachmentFetcher(reader, new MailAccounts(List.of(ACCOUNT)));

    @Test
    void fetchesThePartOfTheIndexedFolderAndUidValidityAndClosesTheSession() {
        when(reader.open(ACCOUNT)).thenReturn(session);
        when(session.fetchPart(new FolderRef("Archive", FolderRole.OTHER), 7, 42, "2.1", 10))
                .thenReturn(Optional.of(new byte[] {1, 2, 3}));

        assertThat(fetcher.download(SOURCE, 10)).isEqualTo(new Downloaded(new byte[] {1, 2, 3}));
        verify(session).close();
    }

    @Test
    void morePartBytesThanTheLimitAreTooLarge() {
        when(reader.open(ACCOUNT)).thenReturn(session);
        when(session.fetchPart(any(), anyLong(), anyLong(), anyString(), anyInt()))
                .thenReturn(Optional.of(new byte[3]));

        assertThat(fetcher.download(SOURCE, 2)).isInstanceOf(TooLarge.class);
        assertThat(fetcher.download(SOURCE, 3)).isInstanceOf(Downloaded.class);
    }

    @Test
    void aMissingPartIsGone() {
        when(reader.open(ACCOUNT)).thenReturn(session);
        when(session.fetchPart(any(), anyLong(), anyLong(), anyString(), anyInt())).thenReturn(Optional.empty());

        assertThat(fetcher.download(SOURCE, 10)).isInstanceOf(Gone.class);
        verify(session).close();
    }

    @Test
    void anAccountNoLongerConfiguredIsGoneWithoutConnecting() {
        assertThat(fetcher.download(new Source("removed", "INBOX", 1, 1, "1"), 10)).isInstanceOf(Gone.class);
        verifyNoInteractions(reader);
    }

    @Test
    void serverFailuresBecomeADownloadExceptionWithoutTheCause() {
        when(reader.open(ACCOUNT)).thenReturn(session);
        when(session.fetchPart(any(), anyLong(), anyLong(), anyString(), anyInt()))
                .thenThrow(new MailServerException("server said: invented subject line"));

        Throwable thrown = catchThrowable(() -> fetcher.download(SOURCE, 10));

        assertThat(thrown).isInstanceOf(AttachmentDownloadException.class).hasNoCause()
                .hasMessageNotContaining("invented subject line");
        verify(session).close();
    }
}
