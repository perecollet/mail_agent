package dev.perecollet.mailagent.sync.adapter.out.imap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import dev.perecollet.mailagent.sync.domain.HtmlTextConverter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class HtmlToTextTest {

    private final HtmlTextConverter converter = new HtmlToText();

    @Test
    void keepsTheLineStructure() {
        String text = converter.toText(
                "<html><body><p>Hello there</p><p>First<br>Second</p><ul><li>apples</li><li>pears</li></ul></body></html>");

        assertThat(text.lines().map(String::strip).filter(line -> !line.isEmpty()))
                .containsExactly("Hello there", "First", "Second", "apples", "pears");
    }

    @Test
    void decodesEntitiesAndDropsScriptsAndStyles() {
        String text = converter.toText(
                "<head><style>p {color: red}</style></head><body><script>alert(1)</script><p>Fish &amp; chips</p></body>");

        assertThat(text).contains("Fish & chips").doesNotContain("color", "alert");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "<blockquote>quoted history</blockquote>",
        "<div class=\"gmail_quote\">quoted history</div>",
        "<div id=\"divRplyFwdMsg\">quoted history</div>"
    })
    void removesQuoteContainersOnlyWhenAsked(String quote) {
        String html = "<body><div>my answer</div>" + quote + "</body>";

        assertThat(converter.toTextWithoutQuotes(html)).contains("my answer").doesNotContain("quoted history");
        assertThat(converter.toText(html)).contains("my answer", "quoted history");
    }

    @Test
    void keepsABlockquoteUsedForIndentation() {
        String html = "<body><p>my answer</p>"
                + "<blockquote style=\"margin:0 0 0 40px;border:none\">indented point</blockquote>"
                + "<blockquote>quoted history</blockquote></body>";

        assertThat(converter.toTextWithoutQuotes(html))
                .contains("my answer", "indented point")
                .doesNotContain("quoted history");
    }

    @Test
    void removesAnOutlookQuoteWithALeftBorder() {
        String html = "<body><p>my answer</p>"
                + "<blockquote style=\"border:none;border-left:solid blue 1.5pt;padding:0 0 0 4pt\">quoted history"
                + "</blockquote></body>";

        assertThat(converter.toTextWithoutQuotes(html).strip()).isEqualTo("my answer");
    }

    @Test
    void removesAQuoteNestedInsideAnIndentationBlockquote() {
        String html = "<body><blockquote style=\"margin:0 0 0 40px;border:none\">"
                + "<p>indented before</p><blockquote>quoted history</blockquote><p>indented after</p>"
                + "</blockquote></body>";

        assertThat(converter.toTextWithoutQuotes(html))
                .contains("indented before", "indented after")
                .doesNotContain("quoted history");
    }

    @Test
    void removesEverythingFromAnOutlookReplyHeaderOn() {
        String html = """
                <html><body>
                <div>my answer</div>
                <div id="appendonsend"></div>
                <hr style="display:inline-block;width:98%">
                <div id="divRplyFwdMsg" dir="ltr"><font><b>From:</b> Sender &lt;sender@example.com&gt;<br>
                <b>Subject:</b> Invented subject</font><div>&nbsp;</div></div>
                <div>quoted history</div>
                <p>older paragraph</p>
                </body></html>
                """;

        assertThat(converter.toTextWithoutQuotes(html).strip()).isEqualTo("my answer");
    }

    @Test
    void keepsAReplyWrittenBetweenTwoQuotes() {
        String html = "<body><blockquote>first question</blockquote><p>interleaved answer</p>"
                + "<blockquote>second question</blockquote></body>";

        assertThat(converter.toTextWithoutQuotes(html).strip()).isEqualTo("interleaved answer");
    }

    @ParameterizedTest
    @NullAndEmptySource
    void returnsAnEmptyStringForMissingHtml(String html) {
        assertThat(converter.toText(html)).isEmpty();
        assertThat(converter.toTextWithoutQuotes(html)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"<div><p>unclosed", "<<<>>></ </p", "<table><div></table></blockquote>", "\u0000<\u0000>"})
    void neverThrowsOnMalformedHtml(String html) {
        assertThatCode(() -> {
                    converter.toText(html);
                    converter.toTextWithoutQuotes(html);
                })
                .doesNotThrowAnyException();
    }
}
