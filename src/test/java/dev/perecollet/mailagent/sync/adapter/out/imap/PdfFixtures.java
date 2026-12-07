package dev.perecollet.mailagent.sync.adapter.out.imap;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;

/** Small PDFs generated on the fly, with invented content only. */
final class PdfFixtures {

    private PdfFixtures() {}

    /** A one-page PDF carrying an uncompressed stream of {@code paddingBytes}, to reach a given size. */
    static byte[] paddedPdf(String text, int paddingBytes) {
        try (PDDocument document = Loader.loadPDF(pdf(text));
                ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDStream padding = new PDStream(document, new ByteArrayInputStream(new byte[paddingBytes]));
            document.getDocumentCatalog().getCOSObject().setItem(COSName.getPDFName("Padding"), padding);
            document.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** One page per argument. */
    static byte[] pdf(String... pageTexts) {
        try (PDDocument document = new PDDocument();
                ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            for (String text : pageTexts) {
                PDPage page = new PDPage();
                document.addPage(page);
                try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                    content.beginText();
                    content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                    content.newLineAtOffset(50, 700);
                    content.showText(text);
                    content.endText();
                }
            }
            document.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
