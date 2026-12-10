package dev.perecollet.mailagent.sync.adapter.out.imap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Optional;
import java.util.stream.IntStream;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSStream;
import org.junit.jupiter.api.Test;

class PdfTextExtractorTest {

    private static final long MIB = 1024 * 1024;

    private final PdfTextExtractor extractor = new PdfTextExtractor();

    @Test
    void extractsTheTextOfEveryPage() {
        assertThat(extract(PdfFixtures.pdf("Invented invoice", "Second page total")))
                .hasValueSatisfying(text -> assertThat(text).contains("Invented invoice", "Second page total"));
    }

    @Test
    void readsOnlyTheFirstTwentyPages() {
        String[] pages = IntStream.rangeClosed(1, 21)
                .mapToObj(page -> "marker-" + page + "-end")
                .toArray(String[]::new);

        assertThat(extract(PdfFixtures.pdf(pages))).hasValueSatisfying(text -> assertThat(text)
                .contains("marker-1-end", "marker-20-end")
                .doesNotContain("marker-21-end"));
    }

    @Test
    void returnsEmptyForBytesThatAreNotAPdf() {
        assertThat(extract("this is not a pdf".getBytes(StandardCharsets.US_ASCII))).isEmpty();
        assertThat(extract(new byte[0])).isEmpty();
    }

    @Test
    void doesNotThrowForATruncatedPdf() {
        byte[] whole = PdfFixtures.pdf("Invented invoice");

        assertThat(extract(Arrays.copyOf(whole, 40))).isEmpty();
    }

    /** A hostile PDF can recurse PDFBox to death; the overflow is simulated while the document is being read. */
    @Test
    void returnsEmptyWhenReadingOverflowsTheStack() {
        InputStream overflowing = new InputStream() {
            @Override
            public int read() {
                throw new StackOverflowError();
            }
        };

        assertThat(extractor.extractText(overflowing)).isEmpty();
    }

    /** 256 MiB of inflated content from a tiny file: without the budget PDFBox would buffer all of it in heap. */
    @Test
    void returnsEmptyForADecompressionBomb() {
        byte[] bomb = PdfFixtures.bombPdf("Invented invoice", 256 * MIB);

        assertThat(bomb.length).isLessThan((int) MIB);
        assertThat(extract(bomb)).isEmpty();
    }

    @Test
    void readsAFlateContentStreamWithinTheBudget() {
        assertThat(small().extractText(new ByteArrayInputStream(PdfFixtures.bombPdf("Invented invoice", MIB / 2))))
                .hasValueSatisfying(text -> assertThat(text).contains("Invented invoice"));
        assertThat(small().extractText(new ByteArrayInputStream(PdfFixtures.bombPdf("Invented invoice", 2 * MIB))))
                .isEmpty();
    }

    /** Skipping images depends on where a stream is used, not on what its own dictionary claims. */
    @Test
    void returnsEmptyForABombLabelledAsAnImageButUsedAsPageContents() {
        byte[] pdf = PdfFixtures.edit(PdfFixtures.pdf("Invented invoice"), document -> PdfFixtures
                .replaceContents(document, 0, 4 * MIB)
                .setItem(COSName.SUBTYPE, COSName.IMAGE));

        assertThat(small().extractText(new ByteArrayInputStream(pdf))).isEmpty();
    }

    @Test
    void returnsEmptyForABombBehindAFilterChain() {
        byte[] pdf = PdfFixtures.edit(PdfFixtures.pdf("Invented invoice"), document -> {
            COSStream stream = document.getDocument().createCOSStream();
            ByteArrayOutputStream deflated = new ByteArrayOutputStream();
            PdfFixtures.deflate(new byte[0], 4 * MIB, deflated);
            try (OutputStream raw = stream.createRawOutputStream()) {
                raw.write(HexFormat.of().formatHex(deflated.toByteArray()).getBytes(StandardCharsets.US_ASCII));
                raw.write('>');
            }
            COSArray filters = new COSArray();
            filters.add(COSName.ASCII_HEX_DECODE);
            filters.add(COSName.FLATE_DECODE);
            stream.setItem(COSName.FILTER, filters);
            document.getPage(0).getCOSObject().setItem(COSName.getPDFName("Extra"), stream);
        });

        assertThat(small().extractText(new ByteArrayInputStream(pdf))).isEmpty();
    }

    @Test
    void returnsEmptyWhenStreamsTogetherExceedTheDocumentBudget() {
        byte[] pdf = PdfFixtures.edit(PdfFixtures.pdf("Invented invoice"), document -> {
            for (int i = 0; i < 3; i++) {
                PdfFixtures.addDeflatedStream(document, "Extra" + i, MIB - 1024);
            }
        });

        assertThat(small().extractText(new ByteArrayInputStream(pdf))).isEmpty();
    }

    @Test
    void returnsEmptyForAPredictorRowLargerThanTheBudget() {
        byte[] pdf = PdfFixtures.edit(PdfFixtures.pdf("Invented invoice"), document -> {
            COSDictionary parameters = new COSDictionary();
            parameters.setInt(COSName.PREDICTOR, 12);
            parameters.setInt(COSName.COLUMNS, 1 << 30);
            PdfFixtures.addDeflatedStream(document, "Extra", 16).setItem(COSName.DECODE_PARMS, parameters);
        });

        assertThat(small().extractText(new ByteArrayInputStream(pdf))).isEmpty();
    }

    /** The stripper never decodes images, so a large photo does not count against the budget. */
    @Test
    void ignoresImagesLargerThanTheBudget() {
        byte[] pdf = PdfFixtures.pdfWithImage("Invented invoice", 1024); // 3 MiB of decoded RGB

        assertThat(small().extractText(new ByteArrayInputStream(pdf)))
                .hasValueSatisfying(text -> assertThat(text).contains("Invented invoice"));
    }

    @Test
    void ignoresStreamsOfPagesThatAreNotRead() {
        String[] pages = IntStream.rangeClosed(1, 21).mapToObj(page -> "page-" + page).toArray(String[]::new);
        byte[] pdf = PdfFixtures.edit(PdfFixtures.pdf(pages), document -> PdfFixtures.replaceContents(document, 20, 4 * MIB));

        assertThat(small().extractText(new ByteArrayInputStream(pdf)))
                .hasValueSatisfying(text -> assertThat(text).contains("page-1", "page-20"));
    }

    /** A corrupt stream is not a bomb: the stripper, not the budget check, decides whether the PDF is readable. */
    @Test
    void toleratesACorruptStreamTheStripperDoesNotNeed() {
        byte[] pdf = PdfFixtures.edit(PdfFixtures.pdf("Invented invoice"), document -> {
            COSStream corrupt = document.getDocument().createCOSStream();
            corrupt.setItem(COSName.FILTER, COSName.FLATE_DECODE);
            try (OutputStream raw = corrupt.createRawOutputStream()) {
                raw.write("not deflated at all".getBytes(StandardCharsets.US_ASCII));
            }
            document.getPage(0).getCOSObject().setItem(COSName.getPDFName("Extra"), corrupt);
        });

        assertThat(small().extractText(new ByteArrayInputStream(pdf)))
                .hasValueSatisfying(text -> assertThat(text).contains("Invented invoice"));
    }

    @Test
    void rejectsInconsistentLimits() {
        assertThatThrownBy(() -> new PdfTextExtractor(0, MIB, 10)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PdfTextExtractor(2 * MIB, MIB, 10)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PdfTextExtractor(MIB, MIB, 0)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void cutsTheTextAtTheCap() {
        PdfTextExtractor capped = new PdfTextExtractor(MIB, 2 * MIB, 50);
        byte[] pdf = PdfFixtures.pdf("a".repeat(40), "b".repeat(40));

        assertThat(capped.extractText(new ByteArrayInputStream(pdf))).hasValueSatisfying(text -> assertThat(text)
                .hasSize(50)
                .startsWith("a".repeat(40))
                .doesNotContain("b".repeat(40)));
    }

    /** 1 MiB per stream, 2 MiB per document. */
    private static PdfTextExtractor small() {
        return new PdfTextExtractor(MIB, 2 * MIB, 1000);
    }

    private Optional<String> extract(byte[] bytes) {
        return extractor.extractText(new ByteArrayInputStream(bytes));
    }
}
