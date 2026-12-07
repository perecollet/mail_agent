package dev.perecollet.mailagent.sync.adapter.out.imap;

import dev.perecollet.mailagent.sync.domain.HtmlTextConverter;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.select.NodeTraversor;
import org.jsoup.select.NodeVisitor;
import org.springframework.stereotype.Component;

/**
 * Converts HTML bodies to plain text with Jsoup, keeping the line structure: line breaks, paragraphs, list items
 * and table rows become new lines, and runs of blank lines collapse into one. Never throws.
 */
@Component
public class HtmlToText implements HtmlTextConverter {

    /** Elements that end a line. */
    private static final Set<String> LINE_ELEMENTS = Set.of("div", "li", "tr", "dt", "dd", "address", "section",
            "article", "header", "footer", "center");

    /** Elements that are separated from their surroundings by a blank line. */
    private static final Set<String> PARAGRAPH_ELEMENTS = Set.of("p", "h1", "h2", "h3", "h4", "h5", "h6", "ul",
            "ol", "dl", "table", "blockquote", "pre", "hr");

    private static final Set<String> CELL_ELEMENTS = Set.of("td", "th");

    /** Content that is never text. */
    private static final String NON_TEXT = "script, style, noscript, template, head, title";

    /** Containers that hold only the quoted message. */
    private static final String QUOTE_CONTAINERS = String.join(", ",
            "div.gmail_quote",           // Gmail
            "div.yahoo_quoted",          // Yahoo Mail
            "div.moz-cite-prefix",       // Thunderbird "On … wrote:" line
            "div.OutlookMessageHeader"); // older Outlook

    /**
     * Markers after which everything at the same level is quoted history: Outlook's reply/forward header block
     * and its "append on send" marker.
     */
    private static final List<String> QUOTE_STARTS = List.of("#divRplyFwdMsg", "#appendonsend");

    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern HORIZONTAL_SPACE = Pattern.compile("[ \\t\\x0B\\f\\u00A0]+");
    private static final Pattern SPACE_AROUND_NEWLINE = Pattern.compile(" *\\n *");
    private static final Pattern EXCESS_BLANK_LINES = Pattern.compile("\\n{3,}");

    @Override
    public String toText(String html) {
        return convert(html, false);
    }

    @Override
    public String toTextWithoutQuotes(String html) {
        return convert(html, true);
    }

    private static String convert(String html, boolean removeQuotes) {
        if (html == null || html.isBlank()) {
            return "";
        }
        try {
            Document document = Jsoup.parse(html);
            document.select(NON_TEXT).remove();
            if (removeQuotes) {
                removeQuotes(document);
            }
            return tidy(render(document.body()));
        } catch (RuntimeException e) {
            return "";
        }
    }

    private static void removeQuotes(Document document) {
        for (String selector : QUOTE_STARTS) {
            for (Element start : document.select(selector)) {
                while (start.nextSibling() != null) {
                    start.nextSibling().remove();
                }
                start.remove();
            }
        }
        document.select(QUOTE_CONTAINERS).remove();
        // Apple Mail (type=cite), Thunderbird and many others quote with blockquote; editors also use a borderless
        // blockquote just to indent the user's own text, which is kept.
        for (Element blockquote : document.select("blockquote")) {
            if (!isIndentation(blockquote)) {
                blockquote.remove();
            }
        }
    }

    private static boolean isIndentation(Element blockquote) {
        String style = WHITESPACE.matcher(blockquote.attr("style")).replaceAll("").toLowerCase(Locale.ROOT);
        // Outlook quotes as "border:none;border-left:solid …": a left border means a real quote.
        return style.contains("border:none") && !style.contains("border-left");
    }

    private static String render(Element root) {
        StringBuilder text = new StringBuilder();
        NodeTraversor.traverse(new NodeVisitor() {
            @Override
            public void head(Node node, int depth) {
                if (node instanceof TextNode textNode) {
                    text.append(insidePre(textNode) ? textNode.getWholeText() : textNode.text());
                } else if (node instanceof Element element) {
                    String name = element.normalName();
                    if (name.equals("br")) {
                        text.append('\n');
                    } else if (PARAGRAPH_ELEMENTS.contains(name)) {
                        text.append("\n\n");
                    } else if (LINE_ELEMENTS.contains(name)) {
                        endLine(text);
                    }
                }
            }

            @Override
            public void tail(Node node, int depth) {
                if (node instanceof Element element) {
                    String name = element.normalName();
                    if (PARAGRAPH_ELEMENTS.contains(name)) {
                        text.append("\n\n");
                    } else if (LINE_ELEMENTS.contains(name)) {
                        endLine(text);
                    } else if (CELL_ELEMENTS.contains(name)) {
                        text.append(' ');
                    }
                }
            }
        }, root);
        return text.toString();
    }

    private static boolean insidePre(TextNode node) {
        for (Element parent = node.parent() instanceof Element e ? e : null; parent != null; parent = parent.parent()) {
            if (parent.normalName().equals("pre")) {
                return true;
            }
        }
        return false;
    }

    private static void endLine(StringBuilder text) {
        if (!text.isEmpty() && text.charAt(text.length() - 1) != '\n') {
            text.append('\n');
        }
    }

    private static String tidy(String text) {
        String result = text.replace("\r\n", "\n").replace('\r', '\n');
        result = HORIZONTAL_SPACE.matcher(result).replaceAll(" ");
        result = SPACE_AROUND_NEWLINE.matcher(result).replaceAll("\n");
        result = EXCESS_BLANK_LINES.matcher(result).replaceAll("\n\n");
        return result.strip();
    }
}
