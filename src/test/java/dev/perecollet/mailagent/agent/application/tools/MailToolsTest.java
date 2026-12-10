package dev.perecollet.mailagent.agent.application.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.perecollet.mailagent.mail.application.port.in.FindUnanswered;
import dev.perecollet.mailagent.mail.application.port.in.GetDayDigest;
import dev.perecollet.mailagent.mail.application.port.in.GetEmail;
import dev.perecollet.mailagent.mail.application.port.in.GetThread;
import dev.perecollet.mailagent.mail.application.port.in.SearchEmails;
import dev.perecollet.mailagent.mail.domain.AttachmentRef;
import dev.perecollet.mailagent.mail.domain.DayDigest;
import dev.perecollet.mailagent.mail.domain.DayDigestCriteria;
import dev.perecollet.mailagent.mail.domain.Direction;
import dev.perecollet.mailagent.mail.domain.EmailDetail;
import dev.perecollet.mailagent.mail.domain.EmailSummary;
import dev.perecollet.mailagent.mail.domain.ProtectedEmail;
import dev.perecollet.mailagent.mail.domain.SearchCriteria;
import dev.perecollet.mailagent.mail.domain.ThreadView;
import dev.perecollet.mailagent.mail.domain.UnansweredCriteria;
import dev.perecollet.mailagent.mail.domain.UnansweredItem;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The five tools through the registry, as the agent loop calls them, against mocked mail use cases. */
class MailToolsTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final OffsetDateTime DATE = OffsetDateTime.of(2026, 9, 30, 10, 12, 45, 0, ZoneOffset.ofHours(2));

    private final SearchEmails searchEmails = mock(SearchEmails.class);
    private final GetEmail getEmail = mock(GetEmail.class);
    private final GetThread getThread = mock(GetThread.class);
    private final FindUnanswered findUnanswered = mock(FindUnanswered.class);
    private final GetDayDigest getDayDigest = mock(GetDayDigest.class);
    private final ToolRegistry registry = new ToolRegistry(
            MailTools.of(searchEmails, getEmail, getThread, findUnanswered, getDayDigest), List.of("gmail", "icloud"));

    private static final EmailSummary SUMMARY = new EmailSummary(7, DATE, "gmail", Direction.INBOUND,
            "Ana <ana@example.org>", List.of("me@example.com"), "Invoice", false, true, "Your invoice");
    private static final ProtectedEmail PROTECTED = new ProtectedEmail(812, DATE, "icloud");

    private ToolResult call(String tool, String arguments) {
        return registry.execute(tool, JSON.readTree(arguments));
    }

    private static JsonNode json(String text) {
        return JSON.readTree(text);
    }

    // --- search_emails ---------------------------------------------------------------------------------------

    @Test
    void searchMapsEveryArgumentToTheCriteria() {
        when(searchEmails.search(any())).thenReturn(List.of());

        ToolResult result = call("search_emails", """
                {"account": "gmail", "from": "ana", "to": "@example.com", "subject": "invoice", "text": "power",
                 "direction": "outbound", "since": "2026-03-01", "until": "2026-03-31", "unread_only": true,
                 "has_attachments": false, "limit": 5}""");

        assertThat(result).isEqualTo(new ToolResult("{\"emails\":[]}", false));
        verify(searchEmails).search(new SearchCriteria("gmail", "ana", "@example.com", "invoice", "power",
                Direction.OUTBOUND, LocalDate.of(2026, 3, 1), LocalDate.of(2026, 3, 31), true, false, 5));
    }

    @Test
    void searchDirectionAnyAndOmittedFlagsAreNoFilter() {
        when(searchEmails.search(any())).thenReturn(List.of());
        ArgumentCaptor<SearchCriteria> criteria = ArgumentCaptor.forClass(SearchCriteria.class);

        call("search_emails", "{\"from\": \"ana\", \"direction\": \"any\"}");

        verify(searchEmails).search(criteria.capture());
        assertThat(criteria.getValue().direction()).isNull();
        assertThat(criteria.getValue().hasAttachments()).isNull();
        assertThat(criteria.getValue().unreadOnly()).isFalse();
        assertThat(criteria.getValue().limit()).isEqualTo(10);
    }

    @Test
    void searchWithoutAnyFilterIsRejected() {
        assertThat(call("search_emails", "{\"direction\": \"any\", \"from\": \"  \", \"limit\": 3}"))
                .isEqualTo(new ToolResult("Invalid arguments: provide at least one filter.", true));
        verifyNoInteractions(searchEmails);
    }

    @Test
    void searchWithReversedDatesIsAnArgumentError() {
        ToolResult result = call("search_emails", "{\"since\": \"2026-03-02\", \"until\": \"2026-03-01\"}");

        assertThat(result).isEqualTo(new ToolResult("Invalid arguments: since must not be after until.", true));
        verifyNoInteractions(searchEmails);
    }

    @Test
    void searchReturnsSummariesAndRedactedEmails() {
        when(searchEmails.search(any())).thenReturn(List.of(SUMMARY, PROTECTED));

        ToolResult result = call("search_emails", "{\"text\": \"invoice\"}");

        assertThat(json(result.content())).isEqualTo(json("""
                {"emails": [
                  {"id": 7, "date": "2026-09-30T10:12+02:00", "account": "gmail", "direction": "inbound",
                   "from": "Ana <ana@example.org>", "recipients": ["me@example.com"], "subject": "Invoice",
                   "read": false, "has_attachments": true, "snippet": "Your invoice"},
                  {"id": 812, "date": "2026-09-30T10:12+02:00", "account": "icloud", "protected": true}]}"""));
        assertThat(result.content()).doesNotContain("\": ", ", \"", "\n");
    }

    // --- get_email -------------------------------------------------------------------------------------------

    @Test
    void getEmailReturnsTheDetailWithAttachments() {
        when(getEmail.get(7)).thenReturn(Optional.of(new EmailDetail(7, DATE, "gmail", Direction.INBOUND, null,
                List.of("me@example.com"), List.of(), "Invoice", true, "Body text", true,
                List.of(new AttachmentRef(3301, "invoice.pdf", "application/pdf", 1024)))));

        ToolResult result = call("get_email", "{\"id\": 7}");

        assertThat(json(result.content())).isEqualTo(json("""
                {"id": 7, "date": "2026-09-30T10:12+02:00", "account": "gmail", "direction": "inbound",
                 "to": ["me@example.com"], "subject": "Invoice", "read": true, "body": "Body text",
                 "body_truncated": true,
                 "attachments": [{"id": 3301, "name": "invoice.pdf", "type": "application/pdf", "size": 1024}]}"""));
    }

    @Test
    void getEmailOfAProtectedEmailReturnsOnlyIdDateAndAccount() {
        when(getEmail.get(812)).thenReturn(Optional.of(PROTECTED));

        assertThat(json(call("get_email", "{\"id\": 812}").content())).isEqualTo(json(
                "{\"id\": 812, \"date\": \"2026-09-30T10:12+02:00\", \"account\": \"icloud\", \"protected\": true}"));
    }

    @Test
    void getEmailOfAnUnknownIdIsAnError() {
        when(getEmail.get(anyLong())).thenReturn(Optional.empty());

        assertThat(call("get_email", "{\"id\": 99}")).isEqualTo(new ToolResult("No email with that id.", true));
    }

    // --- get_thread ------------------------------------------------------------------------------------------

    @Test
    void getThreadReturnsMessagesAndTruncation() {
        when(getThread.getThread(7)).thenReturn(Optional.of(new ThreadView(List.of(PROTECTED, SUMMARY), true)));

        JsonNode result = json(call("get_thread", "{\"email_id\": 7}").content());

        assertThat(result.path("truncated").booleanValue()).isTrue();
        assertThat(result.path("messages")).extracting(message -> message.path("id").longValue())
                .containsExactly(812L, 7L);
        assertThat(result.path("messages").get(0).propertyNames())
                .containsExactlyInAnyOrder("id", "date", "account", "protected");
    }

    @Test
    void getThreadOfAnUnknownIdIsAnError() {
        when(getThread.getThread(anyLong())).thenReturn(Optional.empty());

        assertThat(call("get_thread", "{\"email_id\": 99}").error()).isTrue();
    }

    // --- find_unanswered -------------------------------------------------------------------------------------

    @Test
    void findUnansweredMapsArgumentsAndAddsDaysWaiting() {
        when(findUnanswered.find(any())).thenReturn(
                List.of(new UnansweredItem(SUMMARY, 3), new UnansweredItem(PROTECTED, 0)));

        ToolResult result = call("find_unanswered", """
                {"since": "2026-09-01", "until": "2026-09-30", "account": "icloud", "to": "bank",
                 "min_age_hours": 48, "limit": 4}""");

        verify(findUnanswered).find(new UnansweredCriteria(LocalDate.of(2026, 9, 1), LocalDate.of(2026, 9, 30),
                "icloud", "bank", 48, 4));
        JsonNode emails = json(result.content()).path("emails");
        assertThat(emails.get(0).path("days_waiting").intValue()).isEqualTo(3);
        assertThat(emails.get(1).propertyNames())
                .containsExactlyInAnyOrder("id", "date", "account", "protected", "days_waiting");
    }

    @Test
    void findUnansweredDefaultsAreLeftToTheService() {
        when(findUnanswered.find(any())).thenReturn(List.of());

        assertThat(call("find_unanswered", "{}")).isEqualTo(new ToolResult("{\"emails\":[]}", false));
        verify(findUnanswered).find(new UnansweredCriteria(null, null, null, null, null, null));
    }

    @Test
    void anOverflowingIntegerIsAnArgumentError() {
        assertThat(call("find_unanswered", "{\"min_age_hours\": 9999999999}"))
                .isEqualTo(new ToolResult("Invalid arguments: min_age_hours is too large.", true));
    }

    // --- get_day_digest --------------------------------------------------------------------------------------

    @Test
    void getDayDigestReturnsTotalsImportantOthersAndProtected() {
        when(getDayDigest.get(new DayDigestCriteria(LocalDate.of(2026, 9, 30), "gmail", 5))).thenReturn(
                new DayDigest(LocalDate.of(2026, 9, 30), new DayDigest.Totals(12, 2, 4, 1), List.of(SUMMARY),
                        List.of(new DayDigest.SenderGroup("news@shop.example", 6)), List.of(PROTECTED)));

        ToolResult result = call("get_day_digest",
                "{\"date\": \"2026-09-30\", \"account\": \"gmail\", \"max_important\": 5}");

        JsonNode digest = json(result.content());
        assertThat(digest.path("date").stringValue()).isEqualTo("2026-09-30");
        assertThat(digest.path("totals")).isEqualTo(
                json("{\"received\": 12, \"sent\": 2, \"important\": 4, \"protected\": 1}"));
        assertThat(digest.path("important").get(0).path("id").longValue()).isEqualTo(7);
        assertThat(digest.path("others")).isEqualTo(json("[{\"sender\": \"news@shop.example\", \"count\": 6}]"));
        assertThat(digest.path("protected")).isEqualTo(json(
                "[{\"id\": 812, \"date\": \"2026-09-30T10:12+02:00\", \"account\": \"icloud\", \"protected\": true}]"));
    }

    @Test
    void getDayDigestRequiresTheDate() {
        assertThat(call("get_day_digest", "{}"))
                .isEqualTo(new ToolResult("Invalid arguments: missing required argument date.", true));
        verifyNoInteractions(getDayDigest);
    }
}
