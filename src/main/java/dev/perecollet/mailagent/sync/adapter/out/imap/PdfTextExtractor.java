package dev.perecollet.mailagent.sync.adapter.out.imap;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Writer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Optional;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSObject;
import org.apache.pdfbox.cos.COSStream;
import org.apache.pdfbox.filter.Filter;
import org.apache.pdfbox.filter.FilterFactory;
import org.apache.pdfbox.io.RandomAccessReadBuffer;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Extracts the text of a PDF attachment with PDFBox, for indexing only. Never throws.
 *
 * <p>PDFBox 3 decodes a filtered stream entirely into heap memory, whatever stream cache the document uses, so a
 * small hostile PDF whose streams inflate to gigabytes (a decompression bomb) would exhaust the heap shared with
 * the bot. Before extracting, every stream the text stripper may decode for the pages it reads is inflated once
 * into a counting sink that gives up past {@value #DEFAULT_MAX_DECODED_STREAM_BYTES} bytes per stream or
 * {@value #DEFAULT_MAX_DECODED_TOTAL_BYTES} bytes per document; such a PDF is unreadable, never an
 * {@link OutOfMemoryError}.
 *
 * <p>Not covered: cross-reference and object streams, which the PDFBox parser itself inflates while loading the
 * document, before any check can run.
 */
@Component
public class PdfTextExtractor {

    /** Only the first pages are read: invoices and receipts put what matters up front. */
    public static final int MAX_PAGES = 20;

    /** Largest decoded size of a single stream; real content streams and fonts are far smaller. */
    public static final long DEFAULT_MAX_DECODED_STREAM_BYTES = 32L * 1024 * 1024;

    /** Largest decoded size of all checked streams together, which also bounds the time spent inflating. */
    public static final long DEFAULT_MAX_DECODED_TOTAL_BYTES = 128L * 1024 * 1024;

    /** Extracted text is cut here; normalization keeps far less ({@code max-body-chars}). */
    public static final int MAX_TEXT_CHARS = 1_000_000;

    /** Links the walk does not follow: other pages, and parts of a page the stripper never decodes. */
    private static final Set<COSName> NOT_READ_BY_THE_STRIPPER = Set.of(
            COSName.PARENT, COSName.ANNOTS, COSName.B, COSName.THUMB, COSName.EF, COSName.DEST, COSName.A,
            COSName.P);

    private final long maxDecodedStreamBytes;
    private final long maxDecodedTotalBytes;
    private final int maxTextChars;

    @Autowired
    public PdfTextExtractor() {
        this(DEFAULT_MAX_DECODED_STREAM_BYTES, DEFAULT_MAX_DECODED_TOTAL_BYTES, MAX_TEXT_CHARS);
    }

    /** Smaller limits let tests prove them without inflating hundreds of megabytes. */
    PdfTextExtractor(long maxDecodedStreamBytes, long maxDecodedTotalBytes, int maxTextChars) {
        if (maxDecodedStreamBytes <= 0 || maxDecodedTotalBytes < maxDecodedStreamBytes || maxTextChars <= 0) {
            throw new IllegalArgumentException("Limits must be positive, total budget >= per-stream budget");
        }
        this.maxTextChars = maxTextChars;
        this.maxDecodedStreamBytes = maxDecodedStreamBytes;
        this.maxDecodedTotalBytes = maxDecodedTotalBytes;
    }

    /**
     * Returns the text of the first {@value #MAX_PAGES} pages, cut at {@value #MAX_TEXT_CHARS} characters, or
     * empty when the PDF cannot be read (corrupt, password-protected, I/O error, streams that inflate beyond the
     * memory budget, structure nested deeply enough to overflow the stack). A PDF without a text layer (a scan)
     * yields an empty string.
     */
    public Optional<String> extractText(InputStream pdf) {
        if (pdf == null) {
            return Optional.empty();
        }
        try (PDDocument document = Loader.loadPDF(new RandomAccessReadBuffer(pdf))) {
            checkDecodedSizes(document);
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setStartPage(1);
            stripper.setEndPage(MAX_PAGES);
            CappedWriter text = new CappedWriter(maxTextChars);
            try {
                stripper.writeText(document, text);
            } catch (CappedWriter.FullException e) {
                // The cap was reached: what was collected so far is the result.
            }
            return Optional.of(text.toString());
        } catch (IOException | RuntimeException e) {
            return Optional.empty();
        } catch (StackOverflowError e) {
            // Hostile or deeply nested PDF structures; the only Error caught on purpose.
            return Optional.empty();
        }
    }

    /**
     * Inflates every stream the text stripper may decode for the first {@value #MAX_PAGES} pages into a counting
     * sink, failing as soon as a budget is exceeded.
     *
     * <p>Streams are found by walking the object graph from those pages (contents, resources, fonts, forms…)
     * without following links to other pages, annotations, thumbnails or embedded files, which the stripper never
     * reads. An image XObject named in an {@code /XObject} resource map is skipped: the stripper does not decode
     * images and large photos are legitimate. Skipping depends on where a stream is reached, not on its own
     * dictionary, so a bomb labelled {@code /Subtype /Image} but used as page contents is still checked. A walk
     * with an explicit stack and a visited set cannot overflow nor loop on cyclic references.
     */
    private void checkDecodedSizes(PDDocument document) throws IOException {
        DecodedBudget budget = new DecodedBudget(maxDecodedTotalBytes);
        Set<COSBase> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        Deque<COSBase> pending = new ArrayDeque<>();
        int pages = Math.min(MAX_PAGES, document.getNumberOfPages());
        for (int i = 0; i < pages; i++) {
            PDPage page = document.getPage(i);
            pending.push(page.getCOSObject());
            PDResources inherited = page.getResources();
            if (inherited != null) {
                pending.push(inherited.getCOSObject());
            }
        }
        while (!pending.isEmpty()) {
            COSBase next = pending.pop();
            COSBase base = next instanceof COSObject reference ? reference.getObject() : next;
            if (base == null || !visited.add(base)) {
                continue;
            }
            if (base instanceof COSArray array) {
                array.forEach(pending::push);
            } else if (base instanceof COSDictionary dictionary) {
                if (dictionary instanceof COSStream stream) {
                    checkDecodedSize(stream, budget);
                }
                pushChildren(dictionary, pending);
            }
        }
    }

    private static void pushChildren(COSDictionary dictionary, Deque<COSBase> pending) {
        for (Map.Entry<COSName, COSBase> entry : dictionary.entrySet()) {
            COSName key = entry.getKey();
            if (NOT_READ_BY_THE_STRIPPER.contains(key)) {
                continue;
            }
            if (COSName.XOBJECT.equals(key) && dictionary.getDictionaryObject(key) instanceof COSDictionary xObjects) {
                for (COSName name : xObjects.keySet()) {
                    if (!(xObjects.getDictionaryObject(name) instanceof COSStream xObject
                            && COSName.IMAGE.equals(xObject.getCOSName(COSName.SUBTYPE)))) {
                        pending.push(xObjects.getItem(name));
                    }
                }
            } else {
                pending.push(entry.getValue());
            }
        }
    }

    /**
     * Applies the stream's filters in turn; only intermediate results (multi-filter chains) are kept in memory.
     * A stream that is merely corrupt is left to the stripper, which tolerates many of them.
     */
    private void checkDecodedSize(COSStream stream, DecodedBudget budget) throws IOException {
        List<COSName> filters = filterNames(stream.getFilters());
        if (filters.isEmpty()) {
            return; // Unfiltered data is already in memory, bounded by the attachment size.
        }
        checkPredictorRows(stream);
        InputStream input = stream.createRawInputStream();
        try {
            for (int i = 0; i < filters.size(); i++) {
                Filter filter = FilterFactory.INSTANCE.getFilter(filters.get(i));
                boolean last = i == filters.size() - 1;
                BoundedSink sink = new BoundedSink(maxDecodedStreamBytes, budget, !last);
                filter.decode(input, sink, stream, i);
                input.close();
                input = last ? InputStream.nullInputStream() : sink.contentAsStream();
            }
        } catch (DecodedSizeExceededException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            // Corrupt data or an unsupported filter, not a bomb: the stripper decides.
        } finally {
            input.close();
        }
    }

    /** A PNG/TIFF predictor allocates a row buffer outside the sink, sized by the attacker's {@code /Columns}. */
    private void checkPredictorRows(COSStream stream) throws DecodedSizeExceededException {
        COSBase parameters = stream.getDictionaryObject(COSName.DP, COSName.DECODE_PARMS);
        List<COSDictionary> dictionaries = new ArrayList<>();
        if (parameters instanceof COSDictionary dictionary) {
            dictionaries.add(dictionary);
        } else if (parameters instanceof COSArray array) {
            for (int i = 0; i < array.size(); i++) {
                if (array.getObject(i) instanceof COSDictionary dictionary) {
                    dictionaries.add(dictionary);
                }
            }
        }
        for (COSDictionary dictionary : dictionaries) {
            if (dictionary.getInt(COSName.PREDICTOR) > 1) {
                long bits = (long) dictionary.getInt(COSName.COLUMNS, 1)
                        * dictionary.getInt(COSName.COLORS, 1)
                        * dictionary.getInt(COSName.BITS_PER_COMPONENT, 8);
                if (bits <= 0 || bits / 8 > maxDecodedStreamBytes) {
                    throw new DecodedSizeExceededException();
                }
            }
        }
    }

    private static List<COSName> filterNames(COSBase filters) {
        List<COSName> names = new ArrayList<>();
        if (filters instanceof COSName name) {
            names.add(name);
        } else if (filters instanceof COSArray array) {
            for (int i = 0; i < array.size(); i++) {
                if (!(array.getObject(i) instanceof COSName name)) {
                    return List.of(); // Malformed: left to the stripper, like any other corrupt stream.
                }
                names.add(name);
            }
        }
        return names;
    }

    /** Decoded bytes left for the whole document. */
    private static final class DecodedBudget {
        private long remaining;

        DecodedBudget(long total) {
            this.remaining = total;
        }

        void spend(int bytes) throws DecodedSizeExceededException {
            remaining -= bytes;
            if (remaining < 0) {
                throw new DecodedSizeExceededException();
            }
        }
    }

    /** Counts decoded bytes against both budgets; keeps them only when another filter has to read them. */
    private static final class BoundedSink extends OutputStream {
        private final long maxBytes;
        private final DecodedBudget budget;
        private final ExposedBuffer kept;
        private long written;

        BoundedSink(long maxBytes, DecodedBudget budget, boolean keep) {
            this.maxBytes = maxBytes;
            this.budget = budget;
            this.kept = keep ? new ExposedBuffer() : null;
        }

        @Override
        public void write(int b) throws IOException {
            count(1);
            if (kept != null) {
                kept.write(b);
            }
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            count(len);
            if (kept != null) {
                kept.write(b, off, len);
            }
        }

        private void count(int bytes) throws DecodedSizeExceededException {
            written += bytes;
            if (written > maxBytes) {
                throw new DecodedSizeExceededException();
            }
            budget.spend(bytes);
        }

        /** Reads the kept bytes in place: a copy would double the peak memory of the chain. */
        InputStream contentAsStream() {
            return kept.asInputStream();
        }
    }

    private static final class ExposedBuffer extends ByteArrayOutputStream {
        InputStream asInputStream() {
            return new ByteArrayInputStream(buf, 0, count);
        }
    }

    /** A stream would inflate beyond the memory budget. */
    private static final class DecodedSizeExceededException extends IOException {
        DecodedSizeExceededException() {
            super("PDF stream inflates beyond the decoded-size budget");
        }
    }

    /** Collects text up to a number of characters, then stops the stripper. */
    private static final class CappedWriter extends Writer {
        private final StringBuilder text = new StringBuilder();
        private final int maxChars;

        CappedWriter(int maxChars) {
            this.maxChars = maxChars;
        }

        @Override
        public void write(char[] chars, int off, int len) throws FullException {
            int room = maxChars - text.length();
            text.append(chars, off, Math.min(len, room));
            if (len > room) {
                throw new FullException();
            }
        }

        @Override
        public void flush() {
            // Nothing buffered.
        }

        @Override
        public void close() {
            // Nothing to release.
        }

        @Override
        public String toString() {
            return text.toString();
        }

        /** The cap was reached; not a failure. */
        static final class FullException extends IOException {
            FullException() {
                super("Text cap reached");
            }
        }
    }
}
