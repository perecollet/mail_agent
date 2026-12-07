package dev.perecollet.mailagent.sync.adapter.out.imap;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Optional;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class PdfTextExtractorTest {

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

    private Optional<String> extract(byte[] bytes) {
        return extractor.extractText(new ByteArrayInputStream(bytes));
    }
}
