package dev.perecollet.mailagent.sync.adapter.out.imap;

import java.io.IOException;
import java.io.InputStream;
import java.util.Optional;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.io.RandomAccessReadBuffer;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.stereotype.Component;

/** Extracts the text of a PDF attachment with PDFBox, for indexing only. Never throws. */
@Component
public class PdfTextExtractor {

    /** Only the first pages are read: invoices and receipts put what matters up front. */
    public static final int MAX_PAGES = 20;

    /**
     * Returns the text of the first {@value #MAX_PAGES} pages, or empty when the PDF cannot be read (corrupt,
     * password-protected, I/O error, structure nested deeply enough to overflow the stack). A PDF without a text
     * layer (a scan) yields an empty string.
     */
    public Optional<String> extractText(InputStream pdf) {
        if (pdf == null) {
            return Optional.empty();
        }
        try (PDDocument document = Loader.loadPDF(new RandomAccessReadBuffer(pdf))) {
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setStartPage(1);
            stripper.setEndPage(MAX_PAGES);
            return Optional.of(stripper.getText(document));
        } catch (IOException | RuntimeException e) {
            return Optional.empty();
        } catch (StackOverflowError e) {
            // Hostile or deeply nested PDF structures; the only Error caught on purpose.
            return Optional.empty();
        }
    }
}
