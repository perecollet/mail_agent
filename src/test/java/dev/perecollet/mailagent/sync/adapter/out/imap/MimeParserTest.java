package dev.perecollet.mailagent.sync.adapter.out.imap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.withSettings;

import dev.perecollet.mailagent.sync.application.port.out.MailServerException;
import dev.perecollet.mailagent.sync.application.service.SyncSettings;
import dev.perecollet.mailagent.sync.domain.ExtractionStatus;
import dev.perecollet.mailagent.sync.domain.FetchedAttachment;
import dev.perecollet.mailagent.sync.domain.FetchedMessage;
import jakarta.activation.DataHandler;
import jakarta.mail.Flags;
import jakarta.mail.FolderClosedException;
import jakarta.mail.Message;
import jakarta.mail.MessageRemovedException;
import jakarta.mail.MessagingException;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import jakarta.mail.util.ByteArrayDataSource;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.Duration;
import java.time.Period;
import java.util.Date;
import java.util.Properties;
import org.eclipse.angus.mail.gimap.GmailMessage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;
import org.mockito.Mockito;

class MimeParserTest {

    private static final Session SESSION = Session.getInstance(new Properties());
    private static final Instant SENT_AT = Instant.parse("2026-03-01T09:15:00Z");
    private static final Instant RECEIVED_AT = Instant.parse("2026-03-01T09:15:07Z");

    private final MimeParser parser = parserWithMaxAttachmentSize(10_000_000);

    // --- bodies ---

    @Test
    void readsAPlainTextMessage() throws Exception {
        FetchedMessage message = parser.parse(7, raw("Content-Type: text/plain; charset=utf-8", "Hello there"));

        assertThat(message.uid()).isEqualTo(7);
        assertThat(message.plainText()).contains("Hello there");
        assertThat(message.html()).isNull();
        assertThat(message.attachments()).isEmpty();
    }

    @Test
    void readsAnHtmlOnlyMessage() throws Exception {
        FetchedMessage message = parser.parse(1, raw("Content-Type: text/html; charset=utf-8", "<p>Hello</p>"));

        assertThat(message.html()).contains("<p>Hello</p>");
        assertThat(message.plainText()).isNull();
        assertThat(message.attachments()).isEmpty();
    }

    @Test
    void readsBothBodiesOfAnAlternative() throws Exception {
        MimeMessage mime = new MimeMessage(SESSION);
        mime.setContent(alternative());

        FetchedMessage message = parser.parse(1, serialized(mime));

        assertThat(message.plainText()).contains("plain version");
        assertThat(message.html()).contains("html version");
        assertThat(message.attachments()).isEmpty();
    }

    @Test
    void readsBodiesAndAttachmentOfANestedMixedMessage() throws Exception {
        FetchedMessage message = parser.parse(
                1,
                serialized(mixed(
                        wrap(alternative()),
                        file("invoice.pdf", "application/pdf", PdfFixtures.pdf("Invented invoice")))));

        assertThat(message.plainText()).contains("plain version");
        assertThat(message.html()).contains("html version");
        assertThat(message.attachments()).singleElement().satisfies(attachment -> {
            assertThat(attachment.partPath()).isEqualTo("2");
            assertThat(attachment.fileName()).isEqualTo("invoice.pdf");
            assertThat(attachment.contentType()).startsWithIgnoringCase("application/pdf");
            assertThat(attachment.inline()).isFalse();
            assertThat(attachment.sizeBytes()).isPositive();
        });
    }

    @Test
    void aTextFileAttachedToAMessageIsNotItsBody() throws Exception {
        FetchedMessage message = parser.parse(
                1,
                serialized(mixed(
                        text("the body", "plain"),
                        file("notes.txt", "text/plain", "attached notes".getBytes(StandardCharsets.US_ASCII)))));

        assertThat(message.plainText()).contains("the body").doesNotContain("attached notes");
        assertThat(message.attachments()).extracting(FetchedAttachment::fileName).containsExactly("notes.txt");
    }

    @Test
    void concatenatesAPlainBodySplitAroundAnInlineImage() throws Exception {
        FetchedMessage message = parser.parse(
                1,
                serialized(mixed(
                        text("text before the photo", "plain"),
                        inlineImage("photo.jpg"),
                        text("text after the photo", "plain"))));

        assertThat(message.plainText()).isEqualTo("text before the photo\ntext after the photo");
        assertThat(message.attachments()).singleElement().satisfies(attachment -> {
            assertThat(attachment.partPath()).isEqualTo("2");
            assertThat(attachment.inline()).isTrue();
        });
    }

    @Test
    void concatenatesAnHtmlBodySplitAroundAnInlineImageInsideAnAlternative() throws Exception {
        MimeMultipart htmlPieces = new MimeMultipart("mixed");
        htmlPieces.addBodyPart(text("<p>before</p>", "html"));
        htmlPieces.addBodyPart(inlineImage("photo.jpg"));
        htmlPieces.addBodyPart(text("<p>after</p>", "html"));
        MimeMultipart alternative = new MimeMultipart("alternative");
        alternative.addBodyPart(text("before\n[photo.jpg]\nafter", "plain"));
        alternative.addBodyPart(wrap(htmlPieces));
        MimeMessage mime = new MimeMessage(SESSION);
        mime.setContent(alternative);

        FetchedMessage message = parser.parse(1, serialized(mime));

        assertThat(message.html()).isEqualTo("<p>before</p>\n<p>after</p>");
        assertThat(message.plainText()).isEqualTo("before\n[photo.jpg]\nafter");
        assertThat(message.attachments()).extracting(FetchedAttachment::partPath).containsExactly("2.2");
    }

    @Test
    void anAlternativeStillKeepsOnlyOneVersionOfEachType() throws Exception {
        MimeMultipart alternative = new MimeMultipart("alternative");
        alternative.addBodyPart(text("first version", "plain"));
        alternative.addBodyPart(text("second version", "plain"));
        alternative.addBodyPart(text("<p>first html</p>", "html"));
        alternative.addBodyPart(text("<p>second html</p>", "html"));
        MimeMessage mime = new MimeMessage(SESSION);
        mime.setContent(alternative);

        FetchedMessage message = parser.parse(1, serialized(mime));

        assertThat(message.plainText()).isEqualTo("first version");
        assertThat(message.html()).isEqualTo("<p>first html</p>");
    }

    @Test
    void doesNotAppendATextPartToABodyReadFromAnotherMultipart() throws Exception {
        FetchedMessage message = parser.parse(
                1, serialized(mixed(wrap(alternative()), text("separate trailing text", "plain"))));

        assertThat(message.plainText()).isEqualTo("plain version");
    }

    @Test
    void anAttachedTextFileBetweenBodyPiecesIsNotPartOfTheBody() throws Exception {
        FetchedMessage message = parser.parse(
                1,
                serialized(mixed(
                        text("first piece", "plain"),
                        file("notes.txt", "text/plain", "attached notes".getBytes(StandardCharsets.US_ASCII)),
                        text("second piece", "plain"))));

        assertThat(message.plainText()).isEqualTo("first piece\nsecond piece");
        assertThat(message.attachments()).extracting(FetchedAttachment::fileName).containsExactly("notes.txt");
    }

    // --- headers ---

    @Test
    void decodesHeadersAndKeepsThreadingHeadersRaw() throws Exception {
        FetchedMessage message = parser.parse(
                1,
                raw(
                        """
                        Date: Sun, 01 Mar 2026 09:15:00 +0000
                        From: =?utf-8?Q?Jos=C3=A9_Ejemplo?= <sender@example.com>
                        To: Me <me@example.com>, other@example.com
                        Cc: copy@example.com
                        Subject: =?utf-8?Q?Reuni=C3=B3n_trimestral?=
                        Message-ID: <Msg-1@Example.com>
                        In-Reply-To: <Parent@Example.com>
                        References: <root@example.com> <Parent@Example.com>
                        List-Unsubscribe: <mailto:unsubscribe@example.com>
                        Content-Type: text/plain""",
                        "body"));

        assertThat(message.sentAt()).isEqualTo(SENT_AT);
        assertThat(message.fromName()).isEqualTo("José Ejemplo");
        assertThat(message.fromAddress()).isEqualTo("sender@example.com");
        assertThat(message.toAddresses()).containsExactly("me@example.com", "other@example.com");
        assertThat(message.ccAddresses()).containsExactly("copy@example.com");
        assertThat(message.subject()).isEqualTo("Reunión trimestral");
        assertThat(message.messageId()).isEqualTo("<Msg-1@Example.com>");
        assertThat(message.inReplyTo()).isEqualTo("<Parent@Example.com>");
        assertThat(message.references()).isEqualTo("<root@example.com> <Parent@Example.com>");
        assertThat(message.hasListUnsubscribe()).isTrue();
    }

    @Test
    void missingHeadersBecomeNullOrEmpty() throws Exception {
        FetchedMessage message = parser.parse(1, raw("Content-Type: text/plain", "body"));

        assertThat(message.sentAt()).isNull();
        assertThat(message.fromAddress()).isNull();
        assertThat(message.fromName()).isNull();
        assertThat(message.toAddresses()).isEmpty();
        assertThat(message.ccAddresses()).isEmpty();
        assertThat(message.subject()).isNull();
        assertThat(message.messageId()).isNull();
        assertThat(message.inReplyTo()).isNull();
        assertThat(message.references()).isNull();
        assertThat(message.hasListUnsubscribe()).isFalse();
    }

    // --- server data ---

    @Test
    void receivedAtIsTheServerDate() throws Exception {
        StubMessage mime = raw("Date: Sun, 01 Mar 2026 09:15:00 +0000", "body");
        mime.receivedDate = Date.from(RECEIVED_AT);

        assertThat(parser.parse(1, mime).receivedAt()).isEqualTo(RECEIVED_AT);
    }

    @Test
    void receivedAtFallsBackToSentAtAndThenToTheEpoch() throws Exception {
        assertThat(parser.parse(1, raw("Date: Sun, 01 Mar 2026 09:15:00 +0000", "body")).receivedAt())
                .isEqualTo(SENT_AT);
        assertThat(parser.parse(1, raw("Subject: no dates", "body")).receivedAt()).isEqualTo(Instant.EPOCH);
    }

    @Test
    void seenComesFromTheSeenFlag() throws Exception {
        StubMessage seen = raw("Subject: a", "body");
        seen.setFlag(Flags.Flag.SEEN, true);

        assertThat(parser.parse(1, seen).seen()).isTrue();
        assertThat(parser.parse(1, raw("Subject: b", "body")).seen()).isFalse();
    }

    @Test
    void providerImportantComesFromTheGmailLabel() throws Exception {
        assertThat(parser.parse(1, gmail("\\Inbox", "\\Important")).providerImportant()).isTrue();
        assertThat(parser.parse(1, gmail("\\Inbox")).providerImportant()).isFalse();
        assertThat(parser.parse(1, raw("Subject: not gmail", "body")).providerImportant()).isFalse();
    }

    @Test
    void peeksImapBodiesSoThatReadingDoesNotMarkThemAsSeen() throws Exception {
        GmailMessage message = gmail();

        parser.parse(1, message);

        InOrder order = inOrder(message);
        order.verify(message).setPeek(true);
        order.verify(message, atLeastOnce()).getContentType();
        verify(message, never()).setFlag(any(), anyBoolean());
        verify(message, never()).setFlags(any(), anyBoolean());
    }

    @Test
    void neverChangesFlags() throws Exception {
        StubMessage mime = serialized(mixed(
                wrap(alternative()), file("a.pdf", "application/pdf", PdfFixtures.pdf("Invented"))));
        StubMessage spy = Mockito.spy(mime);

        parser.parse(1, spy);

        verify(spy, never()).setFlag(any(), anyBoolean());
        verify(spy, never()).setFlags(any(), anyBoolean());
        assertThat(mime.isSet(Flags.Flag.SEEN)).isFalse();
    }

    // --- part paths and attachments ---

    @Test
    void theOnlyPartOfASinglePartMessageIsPartOne() throws Exception {
        StubMessage mime = raw(
                """
                Content-Type: application/zip; name="data.zip"
                Content-Disposition: attachment; filename="data.zip\"""",
                "zzz");

        assertThat(parser.parse(1, mime).attachments())
                .extracting(FetchedAttachment::partPath, FetchedAttachment::fileName)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("1", "data.zip"));
    }

    @Test
    void numbersNestedPartsLikeImapSections() throws Exception {
        MimeMultipart inner = new MimeMultipart("mixed");
        inner.addBodyPart(file("a.zip", "application/zip", new byte[] {1}));
        inner.addBodyPart(file("b.zip", "application/zip", new byte[] {2}));

        FetchedMessage message = parser.parse(
                1,
                serialized(mixed(
                        text("body", "plain"), wrap(inner), file("c.zip", "application/zip", new byte[] {3}))));

        assertThat(message.attachments())
                .extracting(FetchedAttachment::partPath)
                .containsExactly("2.1", "2.2", "3");
    }

    @Test
    void anImageEmbeddedInARelatedBodyIsInline() throws Exception {
        MimeBodyPart logo = file("logo.png", "image/png", new byte[] {1, 2, 3});
        logo.setDisposition(Part.INLINE);
        logo.setContentID("<logo@example.com>");
        MimeMultipart related = new MimeMultipart("related");
        related.addBodyPart(text("<img src=\"cid:logo@example.com\">", "html"));
        related.addBodyPart(logo);
        MimeMessage mime = new MimeMessage(SESSION);
        mime.setContent(related);

        assertThat(parser.parse(1, serialized(mime)).attachments()).singleElement().satisfies(attachment -> {
            assertThat(attachment.partPath()).isEqualTo("2");
            assertThat(attachment.inline()).isTrue();
        });
    }

    @Test
    void aPdfMarkedInlineInAMixedMessageIsARegularAttachment() throws Exception {
        MimeBodyPart pdf = file("invoice.pdf", "application/pdf", PdfFixtures.pdf("Invented invoice"));
        pdf.setDisposition(Part.INLINE);

        FetchedAttachment attachment = onlyAttachment(parser, pdf);

        assertThat(attachment.inline()).isFalse();
        assertThat(attachment.extractionStatus()).isEqualTo(ExtractionStatus.DONE);
        assertThat(attachment.extractedText()).contains("Invented invoice");
    }

    @Test
    void extractsABase64PdfJustUnderTheLimitDespiteItsLargerEncodedSize() throws Exception {
        long max = 3_000_000;
        byte[] pdf = PdfFixtures.paddedPdf("Invented invoice", 2_980_000);
        assertThat((long) pdf.length).isBetween(2_980_000L, max);

        FetchedAttachment attachment =
                onlyAttachment(parserWithMaxAttachmentSize(max), file("big.pdf", "application/pdf", pdf));

        // Line breaks make base64 grow by more than 4/3.
        assertThat(attachment.sizeBytes()).isBetween(max * 4 / 3 + 64 * 1024, max * 3 / 2);
        assertThat(attachment.extractionStatus()).isEqualTo(ExtractionStatus.DONE);
        assertThat(attachment.extractedText()).contains("Invented invoice");
    }

    @Test
    void anUnknownSizeIsNull() throws Exception {
        // A message that was never serialized reports -1 as the size of its parts.
        MimeMessage mime = mixed(text("body", "plain"), file("a.zip", "application/zip", new byte[] {1}));
        mime.saveChanges();

        assertThat(parser.parse(1, mime).attachments()).singleElement().satisfies(attachment ->
                assertThat(attachment.sizeBytes()).isNull());
    }

    @ParameterizedTest
    @ValueSource(strings = {"application/pdf", "application/octet-stream"})
    void extractsTheTextOfAPdf(String contentType) throws Exception {
        FetchedAttachment attachment = onlyAttachment(
                parser, file("invoice.pdf", contentType, PdfFixtures.pdf("Invented invoice")));

        assertThat(attachment.extractionStatus()).isEqualTo(ExtractionStatus.DONE);
        assertThat(attachment.extractedText()).contains("Invented invoice");
    }

    @Test
    void skipsAPdfOverTheSizeLimit() throws Exception {
        FetchedAttachment attachment = onlyAttachment(
                parserWithMaxAttachmentSize(100),
                file("big.pdf", "application/pdf", PdfFixtures.pdf("Invented invoice")));

        assertThat(attachment.extractionStatus()).isEqualTo(ExtractionStatus.SKIPPED);
        assertThat(attachment.extractedText()).isNull();
    }

    @Test
    void skipsAPdfOfUnknownSizeWhoseContentExceedsTheLimit() throws Exception {
        MimeMessage mime = mixed(
                text("body", "plain"), file("big.pdf", "application/pdf", PdfFixtures.pdf("Invented invoice")));
        mime.saveChanges();

        FetchedMessage message = parserWithMaxAttachmentSize(100).parse(1, mime);

        assertThat(message.attachments()).singleElement().satisfies(attachment -> {
            assertThat(attachment.sizeBytes()).isNull();
            assertThat(attachment.extractionStatus()).isEqualTo(ExtractionStatus.SKIPPED);
            assertThat(attachment.extractedText()).isNull();
        });
    }

    @Test
    void skipsAttachmentsThatAreNotPdfs() throws Exception {
        FetchedAttachment attachment =
                onlyAttachment(parser, file("a.zip", "application/zip", new byte[] {1, 2}));

        assertThat(attachment.extractionStatus()).isEqualTo(ExtractionStatus.SKIPPED);
    }

    @Test
    void aCorruptPdfIsMarkedAsFailed() throws Exception {
        FetchedAttachment attachment = onlyAttachment(
                parser, file("bad.pdf", "application/pdf", "not a pdf".getBytes(StandardCharsets.US_ASCII)));

        assertThat(attachment.extractionStatus()).isEqualTo(ExtractionStatus.FAILED);
        assertThat(attachment.extractedText()).isNull();
    }

    // --- charsets ---

    @Test
    void decodesWithTheDeclaredCharset() {
        byte[] latin1 = "Reunión en Córdoba".getBytes(StandardCharsets.ISO_8859_1);

        assertThat(MimeParser.decode(latin1, "ISO-8859-1")).isEqualTo("Reunión en Córdoba");
    }

    @Test
    void decodesUtf8WhenNoCharsetIsDeclared() {
        byte[] utf8 = "Reunión en Córdoba €".getBytes(StandardCharsets.UTF_8);

        assertThat(MimeParser.decode(utf8, null)).isEqualTo("Reunión en Córdoba €");
    }

    @Test
    void fallsBackToLatin1WhenUndeclaredBytesAreNotUtf8() {
        byte[] latin1 = "Reunión en Córdoba".getBytes(StandardCharsets.ISO_8859_1);

        assertThat(MimeParser.decode(latin1, null)).isEqualTo("Reunión en Córdoba");
    }

    @Test
    void treatsAnUnknownCharsetAsUndeclared() {
        assertThat(MimeParser.decode("Córdoba".getBytes(StandardCharsets.UTF_8), "x-invented-charset"))
                .isEqualTo("Córdoba");
        assertThat(MimeParser.decode("Córdoba".getBytes(StandardCharsets.ISO_8859_1), "x-invented-charset"))
                .isEqualTo("Córdoba");
    }

    // --- robustness ---

    @Test
    void anUnknownCharsetDoesNotFailTheMessage() throws Exception {
        StubMessage mime = raw("Subject: odd\nContent-Type: text/plain; charset=x-invented-charset", "body");

        assertThat(parser.parse(1, mime).subject()).isEqualTo("odd");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "Content-Type: multipart/mixed; boundary=\"never-used\"",
        "Content-Type: multipart/mixed",
        "Content-Type: ;;;garbage"
    })
    void brokenStructureDoesNotFailTheMessage(String contentType) throws Exception {
        StubMessage mime = raw("Subject: broken\n" + contentType, "no boundaries here");

        assertThat(parser.parse(1, mime).subject()).isEqualTo("broken");
    }

    @ParameterizedTest
    @ValueSource(strings = {"<<<@@>>>", "\"unterminated <a@example.com", "a@@example..com,,<", "   "})
    void malformedAddressesDoNotFailTheMessage(String address) throws Exception {
        StubMessage mime = raw("Subject: odd\nFrom: " + address + "\nTo: " + address, "body");

        assertThatCode(() -> parser.parse(1, mime)).doesNotThrowAnyException();
        assertThat(parser.parse(1, mime).plainText()).contains("body");
    }

    @Test
    void oneMalformedRecipientKeepsTheValidOnes() throws Exception {
        StubMessage mime = raw(
                """
                To: First <first@example.com>, not an address, second@example.com
                Cc: "Doe, Jane" <jane@example.com>, "unterminated <broken@example.com, copy@example.com""",
                "body");

        FetchedMessage message = parser.parse(1, mime);

        assertThat(message.toAddresses()).containsExactly("first@example.com", "second@example.com");
        assertThat(message.ccAddresses()).containsExactly("jane@example.com", "copy@example.com");
    }

    @Test
    void keepsTheValidMembersOfAGroupRecipient() throws Exception {
        StubMessage mime = raw("To: Team: one@example.com, @@bad, two@example.com;, solo@example.com", "body");

        assertThat(parser.parse(1, mime).toAddresses())
                .containsExactly("one@example.com", "two@example.com", "solo@example.com");
    }

    @Test
    void keepsLocalAndNonAsciiRecipientsThatStrictValidationWouldReject() throws Exception {
        StubMessage mime = raw("To: root, a@@example..com, plain@example.com", "body");

        assertThat(parser.parse(1, mime).toAddresses())
                .containsExactly("root", "a@@example..com", "plain@example.com");
        assertThat(MimeParser.isPlausibleAddress("josé@ejemplo.example")).isTrue();
        assertThat(MimeParser.isPlausibleAddress("not an address")).isFalse();
        assertThat(MimeParser.isPlausibleAddress("@example.com")).isFalse();
    }

    @Test
    void joinsRepeatedRecipientHeadersAndIgnoresEmptyOnes() throws Exception {
        StubMessage mime = raw("To: one@example.com\nTo: two@example.com\nCc: ", "body");

        FetchedMessage message = parser.parse(1, mime);

        assertThat(message.toAddresses()).containsExactly("one@example.com", "two@example.com");
        assertThat(message.ccAddresses()).isEmpty();
    }

    @Test
    void splitsAnAddressListOnlyAtSeparatingCommas() {
        assertThat(MimeParser.splitAddressList(
                        "\"Doe, Jane\" <jane@example.com>, a@example.com (Work, home), <b,c@example.com>,, "))
                .containsExactly(
                        "\"Doe, Jane\" <jane@example.com>", "a@example.com (Work, home)", "<b,c@example.com>");
    }

    @Test
    void ignoresPartsNestedTooDeeplyAndStillReadsTheShallowOnes() throws Exception {
        MimeMultipart nested = new MimeMultipart("mixed");
        nested.addBodyPart(file("buried.zip", "application/zip", new byte[] {1}));
        for (int level = 0; level < 100; level++) {
            MimeMultipart outer = new MimeMultipart("mixed");
            outer.addBodyPart(wrap(nested));
            nested = outer;
        }

        FetchedMessage message = parser.parse(1, serialized(mixed(text("shallow body", "plain"), wrap(nested))));

        assertThat(message.plainText()).contains("shallow body");
        assertThat(message.attachments()).isEmpty();
    }

    @Test
    void keepsAPartAtTheMaximumDepthAndIgnoresOneBelowIt() throws Exception {
        assertThat(parser.parse(1, nestedAttachment(MimeParser.MAX_DEPTH)).attachments()).hasSize(1);
        assertThat(parser.parse(1, nestedAttachment(MimeParser.MAX_DEPTH + 1)).attachments()).isEmpty();
    }

    /** A message whose only attachment sits under {@code depth} multiparts, counting the message itself. */
    private static StubMessage nestedAttachment(int depth) throws Exception {
        MimeMultipart nested = new MimeMultipart("mixed");
        nested.addBodyPart(file("deep.zip", "application/zip", new byte[] {1}));
        for (int level = 1; level < depth; level++) {
            MimeMultipart outer = new MimeMultipart("mixed");
            outer.addBodyPart(wrap(nested));
            nested = outer;
        }
        MimeMessage message = new MimeMessage(SESSION);
        message.setContent(nested);
        return serialized(message);
    }

    // --- server failures ---

    @Test
    void aClosedFolderBecomesAMailServerExceptionWithoutMailContent() throws Exception {
        StubMessage mime = raw("Subject: Secret subject\nFrom: private@example.com", "body");
        mime.failure = new FolderClosedException(null, "Secret subject private@example.com");

        assertMailServerFailure(mime);
    }

    @Test
    void aRemovedMessageBecomesAMailServerException() throws Exception {
        StubMessage mime = raw("Subject: Secret subject\nFrom: private@example.com", "body");
        mime.failure = new MessageRemovedException("Secret subject private@example.com");

        assertMailServerFailure(mime);
    }

    @Test
    void aFolderClosedWhileReadingAnAttachmentIsNotReportedAsAFailedExtraction() throws Exception {
        MimeBodyPart pdf = new MimeBodyPart() {
            @Override
            public InputStream getInputStream() throws MessagingException {
                throw new FolderClosedException(null, "closed");
            }
        };
        pdf.setDataHandler(new DataHandler(new ByteArrayDataSource(new byte[] {1}, "application/pdf")));
        pdf.setHeader("Content-Type", "application/pdf");
        pdf.setDisposition(Part.ATTACHMENT);
        pdf.setFileName("a.pdf");
        MimeMessage mime = mixed(text("body", "plain"), pdf);
        mime.saveChanges();

        assertThat(catchThrowable(() -> parser.parse(1, mime))).isInstanceOf(MailServerException.class);
    }

    private void assertMailServerFailure(Message message) {
        Throwable thrown = catchThrowable(() -> parser.parse(1, message));

        assertThat(thrown).isInstanceOf(MailServerException.class);
        assertThat(thrown.getMessage()).doesNotContain("Secret subject", "private@example.com");
    }

    // --- fixtures ---

    private static MimeParser parserWithMaxAttachmentSize(long bytes) {
        return new MimeParser(new PdfTextExtractor(), new SyncSettings(50, Period.ofMonths(6), 100_000, bytes, Duration.ofDays(7), Duration.ofDays(30)));
    }

    private static StubMessage raw(String headers, String body) throws MessagingException {
        String source = headers.replace("\n", "\r\n") + "\r\n\r\n" + body;
        return new StubMessage(new ByteArrayInputStream(source.getBytes(StandardCharsets.UTF_8)));
    }

    /** Writes the message out and reads it back, so that it looks like one coming from a server. */
    private static StubMessage serialized(MimeMessage message) throws MessagingException, IOException {
        message.setFrom(new InternetAddress("sender@example.com"));
        message.saveChanges();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        message.writeTo(out);
        return new StubMessage(new ByteArrayInputStream(out.toByteArray()));
    }

    private static MimeMessage mixed(MimeBodyPart... parts) throws MessagingException {
        MimeMultipart multipart = new MimeMultipart("mixed");
        for (MimeBodyPart part : parts) {
            multipart.addBodyPart(part);
        }
        MimeMessage message = new MimeMessage(SESSION);
        message.setContent(multipart);
        return message;
    }

    private static MimeMultipart alternative() throws MessagingException {
        MimeMultipart alternative = new MimeMultipart("alternative");
        alternative.addBodyPart(text("plain version", "plain"));
        alternative.addBodyPart(text("<p>html version</p>", "html"));
        return alternative;
    }

    private static MimeBodyPart wrap(MimeMultipart multipart) throws MessagingException {
        MimeBodyPart part = new MimeBodyPart();
        part.setContent(multipart);
        return part;
    }

    private static MimeBodyPart text(String content, String subtype) throws MessagingException {
        MimeBodyPart part = new MimeBodyPart();
        part.setText(content, "utf-8", subtype);
        return part;
    }

    private static MimeBodyPart file(String name, String contentType, byte[] bytes) throws MessagingException {
        MimeBodyPart part = new MimeBodyPart();
        part.setDataHandler(new DataHandler(new ByteArrayDataSource(bytes, contentType)));
        part.setFileName(name);
        part.setDisposition(Part.ATTACHMENT);
        return part;
    }

    /** An image embedded the way Apple Mail does it: inline disposition and a file name, inside the body. */
    private static MimeBodyPart inlineImage(String name) throws MessagingException {
        MimeBodyPart image = file(name, "image/jpeg", new byte[] {1, 2, 3});
        image.setDisposition(Part.INLINE);
        return image;
    }

    private static FetchedAttachment onlyAttachment(MimeParser parser, MimeBodyPart file) throws Exception {
        FetchedMessage message = parser.parse(1, serialized(mixed(text("body", "plain"), file)));
        assertThat(message.attachments()).hasSize(1);
        return message.attachments().getFirst();
    }

    private static GmailMessage gmail(String... labels) throws MessagingException {
        GmailMessage message = mock(
                GmailMessage.class,
                withSettings().defaultAnswer(delegatesTo(raw("Content-Type: text/plain", "body"))));
        doReturn(labels).when(message).getLabels();
        doNothing().when(message).setPeek(anyBoolean());
        return message;
    }

    /** A MimeMessage with a controllable INTERNALDATE, that can also fail like a message of a lost connection. */
    private static class StubMessage extends MimeMessage {

        private Date receivedDate;
        private MessagingException failure;

        StubMessage(InputStream source) throws MessagingException {
            super(SESSION, source);
        }

        @Override
        public Date getReceivedDate() throws MessagingException {
            failIfAsked();
            return receivedDate;
        }

        @Override
        public String[] getHeader(String name) throws MessagingException {
            failIfAsked();
            return super.getHeader(name);
        }

        @Override
        public DataHandler getDataHandler() throws MessagingException {
            failIfAsked();
            return super.getDataHandler();
        }

        @Override
        public synchronized Flags getFlags() throws MessagingException {
            failIfAsked();
            return super.getFlags();
        }

        private void failIfAsked() throws MessagingException {
            if (failure != null) {
                throw failure;
            }
        }
    }
}
