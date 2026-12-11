package dev.perecollet.mailagent.mail.application.service;

import dev.perecollet.mailagent.mail.application.port.in.FindUnanswered;
import dev.perecollet.mailagent.mail.application.port.in.GetDayDigest;
import dev.perecollet.mailagent.mail.application.port.in.GetEmail;
import dev.perecollet.mailagent.mail.application.port.in.GetThread;
import dev.perecollet.mailagent.mail.application.port.in.LocateAttachment;
import dev.perecollet.mailagent.mail.application.port.in.SearchEmails;
import dev.perecollet.mailagent.mail.application.port.in.ViewEmail;
import dev.perecollet.mailagent.mail.application.port.out.EmailQueryRepository;
import dev.perecollet.mailagent.mail.application.port.out.EmailRow;
import dev.perecollet.mailagent.mail.domain.AttachmentLocation;
import dev.perecollet.mailagent.mail.domain.AttachmentRef;
import dev.perecollet.mailagent.mail.domain.DayDigest;
import dev.perecollet.mailagent.mail.domain.DayDigestCriteria;
import dev.perecollet.mailagent.mail.domain.Direction;
import dev.perecollet.mailagent.mail.domain.EmailDetail;
import dev.perecollet.mailagent.mail.domain.EmailSummary;
import dev.perecollet.mailagent.mail.domain.EmailView;
import dev.perecollet.mailagent.mail.domain.ImportancePolicy;
import dev.perecollet.mailagent.mail.domain.ImportanceSignals;
import dev.perecollet.mailagent.mail.domain.Participants;
import dev.perecollet.mailagent.mail.domain.PrivacyPolicy;
import dev.perecollet.mailagent.mail.domain.ProtectedEmail;
import dev.perecollet.mailagent.mail.domain.SearchCriteria;
import dev.perecollet.mailagent.mail.domain.ThreadView;
import dev.perecollet.mailagent.mail.domain.UnansweredCriteria;
import dev.perecollet.mailagent.mail.domain.UnansweredItem;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Read-side use cases behind the agent tools (design §7).
 *
 * <p>Redaction (design D6): every list result goes through {@link #summaryOrProtected}, and {@link #get(long)}
 * checks the same {@link #isProtected} before building a detail. The repository already leaves protected emails out
 * of queries driven by model-chosen filters (content, sender, recipient, flags), so a protected row only reaches
 * this service through account/date listings, the day digest or a thread, and reveals only id, date and account.
 * For a protected email the attachments are never read and {@link ImportancePolicy} is never consulted.
 *
 * <p>{@link #view} and {@link #locate} serve the bot's buttons on behalf of the user (design §9) and are not
 * redacted; they never reach the model.
 *
 * <p>Dates use the clock's zone. Truncation happens here. Nothing here logs email data.
 */
public class MailQueryService
        implements SearchEmails, GetEmail, GetThread, FindUnanswered, GetDayDigest, ViewEmail, LocateAttachment {

    static final int LIST_SNIPPET_CHARS = 200;
    static final int THREAD_SNIPPET_CHARS = 500;
    static final int UNANSWERED_DEFAULT_DAYS = 14;
    static final String UNKNOWN_SENDER = "(unknown sender)";

    private final EmailQueryRepository repository;
    private final PrivacyPolicy privacy;
    private final ImportancePolicy importance;
    private final Clock clock;

    public MailQueryService(
            EmailQueryRepository repository, PrivacyPolicy privacy, ImportancePolicy importance, Clock clock) {
        this.repository = Objects.requireNonNull(repository, "repository");
        this.privacy = Objects.requireNonNull(privacy, "privacy");
        this.importance = Objects.requireNonNull(importance, "importance");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public List<EmailView> search(SearchCriteria criteria) {
        Objects.requireNonNull(criteria, "criteria");
        return repository.search(criteria, zone()).stream()
                .limit(criteria.limit()) // defensive: the repository already applies it
                .map(row -> summaryOrProtected(row, LIST_SNIPPET_CHARS))
                .toList();
    }

    @Override
    public Optional<EmailView> get(long id) {
        return repository.findEmail(id).map(this::detailOrProtected);
    }

    /** Owner only: not redacted (design §9). */
    @Override
    public Optional<EmailDetail> view(long id) {
        return repository.findEmail(id).map(this::detail);
    }

    /** Owner only: not redacted (design §9). */
    @Override
    public Optional<AttachmentLocation> locate(long attachmentId) {
        return repository.findAttachmentLocation(attachmentId);
    }

    @Override
    public Optional<ThreadView> getThread(long emailId) {
        List<EmailRow> rows = repository.findThread(emailId, ThreadView.MAX_MESSAGES + 1);
        Optional<EmailRow> anchor = rows.stream().filter(row -> row.id() == emailId).findFirst();
        if (anchor.isEmpty()) {
            // unknown email; the repository always returns the anchor otherwise, so fail closed
            return Optional.empty();
        }
        if (isProtected(anchor.get())) {
            // replies (their subjects, senders, snippets) would reveal a protected email: show it alone
            return Optional.of(new ThreadView(List.of(protectedEmail(anchor.get())), false));
        }
        // the repository returns the anchor plus the newest rows, oldest first: drop the oldest non-anchor rows
        int excess = Math.max(0, rows.size() - ThreadView.MAX_MESSAGES);
        List<EmailView> messages = new ArrayList<>();
        for (EmailRow row : rows) {
            if (excess > 0 && row.id() != emailId) {
                excess--;
                continue;
            }
            messages.add(summaryOrProtected(row, THREAD_SNIPPET_CHARS));
        }
        return Optional.of(new ThreadView(messages, rows.size() > ThreadView.MAX_MESSAGES));
    }

    @Override
    public List<UnansweredItem> find(UnansweredCriteria criteria) {
        Objects.requireNonNull(criteria, "criteria");
        UnansweredCriteria effective = criteria.since() != null
                ? criteria
                : criteria.withSince(LocalDate.now(clock).minusDays(UNANSWERED_DEFAULT_DAYS));
        Instant now = clock.instant();
        return repository.findUnanswered(effective, zone(), now).stream()
                .limit(effective.limit()) // defensive: the repository already applies it
                .map(row -> new UnansweredItem(
                        summaryOrProtected(row, LIST_SNIPPET_CHARS),
                        Math.max(0, Duration.between(row.receivedAt(), now).toDays())))
                .toList();
    }

    @Override
    public DayDigest get(DayDigestCriteria criteria) {
        Objects.requireNonNull(criteria, "criteria");
        int received = 0;
        int sent = 0;
        List<EmailRow> important = new ArrayList<>();
        List<ProtectedEmail> protectedEmails = new ArrayList<>();
        Map<String, SenderCount> others = new LinkedHashMap<>();
        for (EmailRow row : repository.findDay(criteria.date(), criteria.account(), zone())) {
            if (row.direction() == Direction.OUTBOUND) {
                sent++;
            } else {
                received++;
            }
            if (isProtected(row)) {
                protectedEmails.add(protectedEmail(row));
            } else if (importance.isImportant(signals(row))) {
                important.add(row);
            } else if (row.direction() == Direction.INBOUND) {
                String key = row.fromAddress() == null ? "" : row.fromAddress().toLowerCase(Locale.ROOT);
                others.computeIfAbsent(key, k -> new SenderCount(senderOrUnknown(row))).count++;
            }
        }
        List<DayDigest.SenderGroup> groups = others.values().stream()
                .map(group -> new DayDigest.SenderGroup(group.sender, group.count))
                .sorted(Comparator.comparingInt(DayDigest.SenderGroup::count).reversed())
                .toList();
        // the most recent important emails, whatever order the repository returned
        List<EmailView> mostRecentImportant = important.stream()
                .sorted(Comparator.comparing(EmailRow::receivedAt).reversed()
                        .thenComparing(EmailRow::id, Comparator.reverseOrder()))
                .limit(criteria.maxImportant())
                // protected rows never get here; re-checking is deliberate defense in depth
                .map(row -> summaryOrProtected(row, LIST_SNIPPET_CHARS))
                .toList();
        DayDigest.Totals totals =
                new DayDigest.Totals(received, sent, important.size(), protectedEmails.size());
        return new DayDigest(criteria.date(), totals, mostRecentImportant, groups, protectedEmails);
    }

    /** The redaction point for list results (design D6). */
    private EmailView summaryOrProtected(EmailRow row, int snippetChars) {
        if (isProtected(row)) {
            return protectedEmail(row);
        }
        List<String> recipients = Stream.concat(row.to().stream(), row.cc().stream())
                .limit(EmailSummary.MAX_RECIPIENTS)
                .toList();
        return new EmailSummary(row.id(), date(row), row.account(), row.direction(), sender(row), recipients,
                row.subject(), row.seen(), row.hasAttachments(), snippet(row.bodyStripped(), snippetChars));
    }

    /** The redaction point for {@code get_email}: attachment names are content too, so they are not even read. */
    private EmailView detailOrProtected(EmailRow row) {
        if (isProtected(row)) {
            return protectedEmail(row);
        }
        return detail(row);
    }

    /** The whole detail, attachments included; callers decide whether the row may be shown. */
    private EmailDetail detail(EmailRow row) {
        String body = cut(row.bodyStripped(), EmailDetail.MAX_BODY_CHARS);
        boolean cutHere = row.bodyStripped() != null && body.length() < row.bodyStripped().length();
        List<AttachmentRef> attachments = repository.findAttachments(row.id()).stream()
                .map(a -> new AttachmentRef(a.id(), a.filename(), a.contentType(), a.sizeBytes()))
                .toList();
        return new EmailDetail(row.id(), date(row), row.account(), row.direction(), sender(row), row.to(), row.cc(),
                row.subject(), row.seen(), body, row.bodyTruncated() || cutHere, attachments);
    }

    private boolean isProtected(EmailRow row) {
        return privacy.isProtected(new Participants(
                row.fromAddress(), row.to(), row.cc(), row.direction() == Direction.OUTBOUND));
    }

    private ProtectedEmail protectedEmail(EmailRow row) {
        return new ProtectedEmail(row.id(), date(row), row.account());
    }

    private static ImportanceSignals signals(EmailRow row) {
        return new ImportanceSignals(row.direction() == Direction.OUTBOUND, row.providerImportant(),
                row.hasListUnsubscribe(), row.directRecipient(), row.knownCorrespondent());
    }

    private OffsetDateTime date(EmailRow row) {
        return OffsetDateTime.ofInstant(row.receivedAt(), zone());
    }

    private ZoneId zone() {
        return clock.getZone();
    }

    /** {@code Name <address>}, the address alone, or the name alone; null when the email has no sender. */
    private static String sender(EmailRow row) {
        String name = row.fromName() == null || row.fromName().isBlank() ? null : row.fromName().strip();
        if (row.fromAddress() == null) {
            return name;
        }
        return name == null ? row.fromAddress() : "%s <%s>".formatted(name, row.fromAddress());
    }

    private static String senderOrUnknown(EmailRow row) {
        String sender = sender(row);
        return sender == null ? UNKNOWN_SENDER : sender;
    }

    /** Whitespace collapsed to single spaces, then cut. */
    private static String snippet(String body, int max) {
        return body == null ? null : cut(body.strip().replaceAll("\\s+", " "), max);
    }

    /** At most {@code max} chars, never splitting a surrogate pair. */
    static String cut(String text, int max) {
        if (text == null || text.length() <= max) {
            return text;
        }
        int end = Character.isHighSurrogate(text.charAt(max - 1)) ? max - 1 : max;
        return text.substring(0, end);
    }

    /** Mutable counter while grouping the digest; never leaves this class. */
    private static final class SenderCount {
        private final String sender;
        private int count;

        private SenderCount(String sender) {
            this.sender = sender;
        }
    }
}
