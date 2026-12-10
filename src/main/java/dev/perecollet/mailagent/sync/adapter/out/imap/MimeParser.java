package dev.perecollet.mailagent.sync.adapter.out.imap;

import dev.perecollet.mailagent.sync.application.port.out.MailServerException;
import dev.perecollet.mailagent.sync.application.service.SyncSettings;
import dev.perecollet.mailagent.sync.domain.ExtractionStatus;
import dev.perecollet.mailagent.sync.domain.FetchedAttachment;
import dev.perecollet.mailagent.sync.domain.FetchedMessage;
import jakarta.mail.Address;
import jakarta.mail.Flags;
import jakarta.mail.FolderClosedException;
import jakarta.mail.Message;
import jakarta.mail.MessageRemovedException;
import jakarta.mail.MessagingException;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.StoreClosedException;
import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.ContentType;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeUtility;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import org.eclipse.angus.mail.gimap.GmailMessage;
import org.eclipse.angus.mail.iap.ConnectionException;
import org.eclipse.angus.mail.imap.IMAPMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Turns a Jakarta Mail {@link Message} into a {@link FetchedMessage}: raw headers, flags, the plain and HTML bodies,
 * and attachment metadata with the IMAP part path of each part (design §5.5).
 *
 * <p>Read-only: it never changes flags or anything else on the server, and IMAP bodies are read with
 * {@code BODY.PEEK}. One malformed message must not block a folder, so unreadable addresses, charsets, content
 * types, encodings and multiparts degrade to {@code null}, empty or {@code FAILED}. Only server and connection
 * failures are thrown, as {@link MailServerException}.
 */
@Component
public class MimeParser {

    private static final Logger log = LoggerFactory.getLogger(MimeParser.class);

    /** Gmail's label for messages it considers important. */
    static final String GMAIL_IMPORTANT = "\\Important";

    /** Upper bound of a text body read into memory; normalization truncates bodies much earlier. */
    static final int MAX_BODY_BYTES = 5 * 1024 * 1024;

    /** Separator between the pieces of a body split around inline images or attachments. */
    static final String BODY_PIECE_SEPARATOR = "\n";

    /** Deeper MIME parts are ignored: hostile nesting must not exhaust the stack. */
    static final int MAX_DEPTH = 20;

    /** Allowance over the encoded-size bound when judging whether to download an attachment. */
    private static final long ENCODED_SIZE_SLACK = 64 * 1024;

    /** Reads whose failure loses content: logged as warnings. */
    private static final Set<String> CONTENT_READS = Set.of("body", "attachment", "multipart");

    private static final String DEFAULT_TEXT_TYPE = "text/plain";
    private static final String UNKNOWN_TYPE = "application/octet-stream";

    private final PdfTextExtractor pdfTextExtractor;
    private final long maxAttachmentSizeBytes;

    public MimeParser(PdfTextExtractor pdfTextExtractor, SyncSettings settings) {
        this.pdfTextExtractor = Objects.requireNonNull(pdfTextExtractor, "pdfTextExtractor");
        this.maxAttachmentSizeBytes = Objects.requireNonNull(settings, "settings").maxAttachmentSizeBytes();
    }

    /**
     * Reads one message.
     *
     * @throws MailServerException if the server or the connection fails while reading it
     */
    public FetchedMessage parse(long uid, Message message) {
        Objects.requireNonNull(message, "message");
        if (message instanceof IMAPMessage imapMessage) {
            imapMessage.setPeek(true); // client-side only: bodies are fetched with BODY.PEEK and \Seen stays as is
        }
        Reader reader = new Reader(uid);

        Instant sentAt = reader.read("sent date", () -> toInstant(message.getSentDate()), null);
        Instant receivedAt = reader.read("received date", () -> toInstant(message.getReceivedDate()), null);
        if (receivedAt == null) {
            receivedAt = sentAt != null ? sentAt : Instant.EPOCH;
        }
        InternetAddress from = reader.read("from", () -> firstAddress(message.getFrom()), null);

        Content content = new Content();
        reader.walk(message, "", 0, null, null, content);

        return new FetchedMessage(
                uid,
                receivedAt,
                sentAt,
                reader.header(message, "Message-ID"),
                reader.header(message, "In-Reply-To"),
                reader.header(message, "References"),
                from == null ? null : from.getAddress(),
                from == null ? null : from.getPersonal(),
                reader.read("to", () -> recipients(message, "To"), List.of()),
                reader.read("cc", () -> recipients(message, "Cc"), List.of()),
                reader.read("subject", message::getSubject, null),
                reader.read("seen flag", () -> message.isSet(Flags.Flag.SEEN), false),
                reader.read("labels", () -> isProviderImportant(message), false),
                reader.read("headers", () -> message.getHeader("List-Unsubscribe") != null, false),
                content.plainText.text,
                content.html.text,
                content.attachments);
    }

    private static boolean isProviderImportant(Message message) throws MessagingException {
        if (message instanceof GmailMessage gmailMessage) {
            String[] labels = gmailMessage.getLabels();
            return labels != null && Arrays.asList(labels).contains(GMAIL_IMPORTANT);
        }
        return false;
    }

    private static Instant toInstant(Date date) {
        return date == null ? null : date.toInstant();
    }

    private static InternetAddress firstAddress(Address[] addresses) {
        if (addresses == null) {
            return null;
        }
        return Arrays.stream(addresses)
                .filter(InternetAddress.class::isInstance)
                .map(InternetAddress.class::cast)
                .findFirst()
                .orElse(null);
    }

    /**
     * Plausible addresses of a recipient header ({@code To} or {@code Cc}), including the members of group addresses.
     * Parsed leniently so that one malformed address drops only itself: the header is parsed as a whole when
     * possible, otherwise address by address, and only what cannot be an address is left out
     * (see {@link #isPlausibleAddress}).
     */
    static List<String> recipients(Part part, String headerName) throws MessagingException {
        String[] values = part.getHeader(headerName);
        if (values == null || values.length == 0) {
            return List.of();
        }
        String value = MimeUtility.unfold(String.join(",", values));
        if (value.isBlank()) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        try {
            addValid(InternetAddress.parseHeader(value, false), result);
        } catch (AddressException e) {
            for (String piece : splitAddressList(value)) {
                try {
                    addValid(InternetAddress.parseHeader(piece, false), result);
                } catch (AddressException malformed) {
                    // this address alone is dropped
                }
            }
        }
        return result;
    }

    private static void addValid(InternetAddress[] addresses, List<String> result) {
        for (InternetAddress address : addresses) {
            try {
                if (address.isGroup()) {
                    InternetAddress[] members = address.getGroup(false);
                    if (members != null) {
                        addValid(members, result);
                    }
                } else if (isPlausibleAddress(address.getAddress())) {
                    result.add(address.getAddress());
                }
            } catch (AddressException malformed) {
                // this group alone is dropped
            }
        }
    }

    /**
     * Deliberately looser than {@link InternetAddress#validate()}: an address that strict validation rejects but a
     * mail client would still show, such as a local user without a domain or a non-ASCII (EAI) address, is kept,
     * because a recipient that disappears could stop matching a protected address (design D6). Only what cannot be
     * a single address is dropped: blanks, whitespace, control or delimiter characters, or an empty side of the
     * {@code @}.
     */
    static boolean isPlausibleAddress(String address) {
        if (address == null || address.isEmpty() || address.startsWith("@") || address.endsWith("@")) {
            return false;
        }
        return address.codePoints().noneMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c)
                || c == '<' || c == '>' || c == ',' || c == '"' || c == ';' || c == ':');
    }

    /**
     * Splits an address list at the commas that separate addresses, ignoring those inside quoted strings, angle
     * brackets and comments. Group syntax is not tracked: in a header too broken to parse as a whole, a group's
     * members may come out as separate pieces or be dropped.
     */
    static List<String> splitAddressList(String value) {
        List<String> pieces = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean quoted = false;
        boolean escaped = false;
        int angle = 0;
        int comment = 0;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (escaped) {
                escaped = false;
            } else if (c == '\\' && (quoted || comment > 0)) {
                escaped = true;
            } else if (c == '"' && comment == 0) {
                quoted = !quoted;
            } else if (!quoted) {
                switch (c) {
                    case '(' -> comment++;
                    case ')' -> comment = Math.max(0, comment - 1);
                    case '<' -> angle += comment == 0 ? 1 : 0;
                    case '>' -> angle = comment == 0 ? Math.max(0, angle - 1) : angle;
                    case ',' -> {
                        if (angle == 0 && comment == 0) {
                            pieces.add(current.toString());
                            current.setLength(0);
                            continue;
                        }
                    }
                    default -> {
                        // part of the current address
                    }
                }
            }
            current.append(c);
        }
        pieces.add(current.toString());
        return pieces.stream().map(String::strip).filter(piece -> !piece.isEmpty()).toList();
    }

    /** What the walk over the MIME tree collects. */
    private static final class Content {
        private final Body plainText = new Body();
        private final Body html = new Body();
        private final List<FetchedAttachment> attachments = new ArrayList<>();
    }

    /**
     * One body type. The first part wins, except that further parts of the same type that are siblings of it inside
     * the same {@code multipart/mixed} are appended: Apple Mail splits a body around inline images that way. Inside
     * a {@code multipart/alternative} each part is a full version of the body, so only the first one counts.
     */
    private static final class Body {
        private String text;
        /** The {@code multipart/mixed} the text was read from, or {@code null} if it cannot be extended. */
        private Multipart source;

        /** Whether a part with this parent (a {@code multipart/mixed}, or {@code null}) should be read. */
        boolean accepts(Multipart mixedParent) {
            return text == null
                    || (mixedParent != null && mixedParent == source && text.length() < MAX_BODY_BYTES);
        }

        void add(String piece, Multipart mixedParent) {
            if (piece == null) {
                return;
            }
            if (text == null) {
                text = piece;
                source = mixedParent;
            } else {
                text = text + BODY_PIECE_SEPARATOR + piece;
            }
        }
    }

    @FunctionalInterface
    private interface MailRead<T> {
        T read() throws MessagingException, IOException;
    }

    /** Reads parts of one message, degrading on malformed content and failing on server errors. */
    private final class Reader {

        private final long uid;

        private Reader(long uid) {
            this.uid = uid;
        }

        /** Returns {@code fallback} when the content is malformed; throws when the server fails. */
        <T> T read(String what, MailRead<T> read, T fallback) {
            try {
                return read.read();
            } catch (MessagingException | IOException | RuntimeException e) {
                if (e instanceof MailServerException serverException) {
                    throw serverException;
                }
                if (isServerFailure(e)) {
                    throw new MailServerException("Failed to read message uid %d from the server".formatted(uid), e);
                }
                // The exception message may contain addresses or names: log only its type. A lost body or
                // attachment (e.g. a server NO/BAD on the fetch) is worth a warning; malformed headers are not.
                if (CONTENT_READS.contains(what)) {
                    log.warn("Message uid {}: unreadable {} ({}), degraded", uid, what, e.getClass().getSimpleName());
                } else {
                    log.debug("Message uid {}: unreadable {} ({}), degraded", uid, what, e.getClass().getSimpleName());
                }
                return fallback;
            }
        }

        /** The first value of a header, unfolded, or {@code null}. */
        String header(Part part, String name) {
            return read(name + " header", () -> {
                String[] values = part.getHeader(name);
                return values == null || values.length == 0 ? null : MimeUtility.unfold(values[0]).strip();
            }, null);
        }

        /**
         * Walks the MIME tree. {@code path} is the IMAP part path of {@code part}; the message itself has the empty
         * path, its single body is part {@code 1}, and the children of a multipart at path {@code p} are
         * {@code p.1}, {@code p.2}… Parts nested deeper than {@link #MAX_DEPTH} multiparts are ignored.
         * {@code parentType} is the base type of the enclosing multipart, {@code null} for the message itself.
         */
        void walk(Part part, String path, int depth, Multipart parent, String parentType, Content content) {
            if (depth > MAX_DEPTH) {
                log.debug("Message uid {}: MIME tree deeper than {} levels, rest ignored", uid, MAX_DEPTH);
                return;
            }
            String type = baseType(part);
            if (type.startsWith("multipart/")) {
                Multipart multipart = read("multipart", () -> part.getContent() instanceof Multipart m ? m : null, null);
                int count = multipart == null ? 0 : read("multipart", multipart::getCount, 0);
                for (int i = 0; i < count; i++) {
                    int index = i;
                    Part child = read("multipart", () -> multipart.getBodyPart(index), null);
                    if (child != null) {
                        String childPath = path.isEmpty() ? String.valueOf(i + 1) : path + "." + (i + 1);
                        walk(child, childPath, depth + 1, multipart, type, content);
                    }
                }
                return;
            }
            String partPath = path.isEmpty() ? "1" : path;
            String disposition = read("disposition", part::getDisposition, null);
            String fileName = read("file name", () -> decodeFileName(part.getFileName()), null);
            boolean attachmentDisposition = Part.ATTACHMENT.equalsIgnoreCase(disposition);
            boolean bodyCandidate = !attachmentDisposition && fileName == null;

            Body body = !bodyCandidate ? null : switch (type) {
                case "text/plain" -> content.plainText;
                case "text/html" -> content.html;
                default -> null;
            };
            if (body != null) {
                Multipart mixedParent = "multipart/mixed".equals(parentType) ? parent : null;
                if (body.accepts(mixedParent)) {
                    body.add(text(part), mixedParent);
                }
                return;
            }
            // Only embedded images are inline: Apple Mail marks regular attachments such as PDFs inline too.
            boolean inline = !attachmentDisposition && type.startsWith("image/")
                    && (Part.INLINE.equalsIgnoreCase(disposition) || "multipart/related".equals(parentType));
            Long size = read("size", () -> {
                int value = part.getSize();
                return value < 0 ? null : (long) value;
            }, null);
            content.attachments.add(attachment(part, partPath, fileName, type, size, inline));
        }

        private FetchedAttachment attachment(
                Part part, String partPath, String fileName, String type, Long size, boolean inline) {
            if (!isPdf(type, fileName)) {
                return FetchedAttachment.withoutText(partPath, fileName, type, size, inline, ExtractionStatus.SKIPPED);
            }
            // IMAP reports the encoded size: base64 is 4/3 of the decoded one plus line breaks (~2.6% more), so
            // 3/2 leaves a safe margin. The bounded read below enforces the exact decoded limit.
            long encodedLimit = maxAttachmentSizeBytes * 3 / 2 + ENCODED_SIZE_SLACK;
            if (size != null && size > encodedLimit) {
                return FetchedAttachment.withoutText(partPath, fileName, type, size, inline, ExtractionStatus.SKIPPED);
            }
            int limit = (int) Math.min(maxAttachmentSizeBytes, Integer.MAX_VALUE - 9L);
            byte[] bytes = read("attachment", () -> {
                try (InputStream in = part.getInputStream()) {
                    return in.readNBytes(limit + 1);
                }
            }, null);
            if (bytes == null) {
                return FetchedAttachment.withoutText(partPath, fileName, type, size, inline, ExtractionStatus.FAILED);
            }
            if (bytes.length > limit) {
                return FetchedAttachment.withoutText(partPath, fileName, type, size, inline, ExtractionStatus.SKIPPED);
            }
            return pdfTextExtractor.extractText(new ByteArrayInputStream(bytes))
                    .map(text -> FetchedAttachment.withText(partPath, fileName, type, size, inline, text))
                    .orElseGet(() -> FetchedAttachment.withoutText(
                            partPath, fileName, type, size, inline, ExtractionStatus.FAILED));
        }

        /** Decoded text of a body part, or {@code null} if it cannot be read. */
        private String text(Part part) {
            byte[] bytes = read("body", () -> {
                try (InputStream in = part.getInputStream()) {
                    return in.readNBytes(MAX_BODY_BYTES);
                }
            }, null);
            if (bytes == null) {
                return null;
            }
            String charset = read("charset", () -> {
                String contentType = part.getContentType();
                return contentType == null ? null : new ContentType(contentType).getParameter("charset");
            }, null);
            return decode(bytes, charset);
        }

        /** Lower-cased base type; {@code text/plain} when missing, {@code application/octet-stream} if malformed. */
        private String baseType(Part part) {
            String contentType = read("content type", part::getContentType, null);
            if (contentType == null || contentType.isBlank()) {
                return DEFAULT_TEXT_TYPE;
            }
            String base = read("content type", () -> new ContentType(contentType).getBaseType(), null);
            return base == null ? UNKNOWN_TYPE : base.toLowerCase(Locale.ROOT);
        }
    }

    private static boolean isPdf(String type, String fileName) {
        return type.equals("application/pdf")
                || (type.equals(UNKNOWN_TYPE) && fileName != null && fileName.toLowerCase(Locale.ROOT).endsWith(".pdf"));
    }

    /** Some clients encode file names as RFC 2047 words, which Jakarta Mail does not decode by default. */
    private static String decodeFileName(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return null;
        }
        if (!fileName.contains("=?")) {
            return fileName;
        }
        try {
            return MimeUtility.decodeText(fileName);
        } catch (IOException | RuntimeException e) {
            return fileName;
        }
    }

    /**
     * Decodes with the declared charset; with none, or an unknown one, tries strict UTF-8 and falls back to
     * ISO-8859-1, which accepts any byte.
     */
    static String decode(byte[] bytes, String declaredCharset) {
        if (declaredCharset != null) {
            try {
                return new String(bytes, Charset.forName(MimeUtility.javaCharset(declaredCharset.strip())));
            } catch (RuntimeException e) {
                // unknown or illegal charset name: fall through
            }
        }
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException e) {
            return new String(bytes, StandardCharsets.ISO_8859_1);
        }
    }

    /** Whether the failure comes from the server or the connection rather than from the message content. */
    static boolean isServerFailure(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof FolderClosedException
                    || cause instanceof StoreClosedException
                    || cause instanceof MessageRemovedException
                    || cause instanceof ConnectionException
                    || cause instanceof SocketException
                    || cause instanceof SocketTimeoutException) {
                return true;
            }
            if (cause.getCause() == cause) {
                break;
            }
        }
        return false;
    }
}
