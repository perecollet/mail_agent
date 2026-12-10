package dev.perecollet.mailagent.sync.adapter.out.imap;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.util.Arrays;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSStream;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;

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

    /** Applies {@code edit} to a parsed copy of {@code pdf} and saves the result. */
    static byte[] edit(byte[] pdf, PdfEdit edit) {
        try (PDDocument document = Loader.loadPDF(pdf);
                ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            edit.apply(document);
            document.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * A one-page PDF whose content stream shows {@code text} and is then padded with spaces up to
     * {@code inflatedBytes}, Flate-compressed: a decompression bomb that is tiny on disk.
     */
    static byte[] bombPdf(String text, long inflatedBytes) {
        return edit(pdf(text), document -> replaceContents(document, 0, inflatedBytes));
    }

    /** Replaces the contents of a page with the same content padded with spaces up to {@code inflatedBytes}. */
    static COSStream replaceContents(PDDocument document, int pageIndex, long inflatedBytes) throws IOException {
        PDPage page = document.getPage(pageIndex);
        byte[] content = page.getContents().readAllBytes();
        COSStream bomb = document.getDocument().createCOSStream();
        bomb.setItem(COSName.FILTER, COSName.FLATE_DECODE);
        try (OutputStream raw = bomb.createRawOutputStream()) {
            deflate(content, inflatedBytes - content.length, raw);
        }
        page.setContents(new PDStream(bomb));
        return bomb;
    }

    /** A Flate stream of {@code spaces} spaces, stored under {@code key} in the page dictionary. */
    static COSStream addDeflatedStream(PDDocument document, String key, long spaces) throws IOException {
        COSStream stream = document.getDocument().createCOSStream();
        stream.setItem(COSName.FILTER, COSName.FLATE_DECODE);
        try (OutputStream raw = stream.createRawOutputStream()) {
            deflate(new byte[0], spaces, raw);
        }
        document.getPage(0).getCOSObject().setItem(COSName.getPDFName(key), stream);
        return stream;
    }

    /** Writes {@code prefix} followed by {@code spaces} spaces, deflated, without buffering the spaces. */
    static void deflate(byte[] prefix, long spaces, OutputStream target) throws IOException {
        byte[] chunk = new byte[1 << 20];
        Arrays.fill(chunk, (byte) ' ');
        DeflaterOutputStream deflater =
                new DeflaterOutputStream(target, new Deflater(Deflater.BEST_COMPRESSION), 1 << 16);
        deflater.write(prefix);
        for (long left = spaces; left > 0; left -= chunk.length) {
            deflater.write(chunk, 0, (int) Math.min(chunk.length, left));
        }
        deflater.finish();
    }

    /** A one-page PDF that also draws a {@code side x side} RGB image, stored Flate-compressed. */
    static byte[] pdfWithImage(String text, int side) {
        return edit(pdf(text), document -> {
            PDImageXObject image = LosslessFactory.createFromImage(
                    document, new BufferedImage(side, side, BufferedImage.TYPE_INT_RGB));
            try (PDPageContentStream content = new PDPageContentStream(
                    document, document.getPage(0), PDPageContentStream.AppendMode.APPEND, true)) {
                content.drawImage(image, 0, 0, 100, 100);
            }
        });
    }

    /** An edit to a parsed document. */
    @FunctionalInterface
    interface PdfEdit {
        void apply(PDDocument document) throws IOException;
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
