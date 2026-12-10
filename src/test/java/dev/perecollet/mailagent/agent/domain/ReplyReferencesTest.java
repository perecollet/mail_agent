package dev.perecollet.mailagent.agent.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.perecollet.mailagent.agent.domain.ReplyReferences.Kind;
import dev.perecollet.mailagent.agent.domain.ReplyReferences.Reference;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ReplyReferencesTest {

    private static final Set<Long> MAILS = Set.of(812L, 900L);
    private static final Set<Long> ATTACHMENTS = Set.of(3301L);

    @Test
    void replacesValidReferencesWithNumberedMarkers() {
        ReplyReferences result = ReplyReferences.resolve(
                "The invoice [[mail:812]] has a PDF [[att:3301]]. See also [[mail:900]].", MAILS, ATTACHMENTS);

        assertThat(result.text()).isEqualTo("The invoice [1] has a PDF [2]. See also [3].");
        assertThat(result.references())
                .containsExactly(
                        new Reference(1, Kind.MAIL, 812),
                        new Reference(2, Kind.ATTACHMENT, 3301),
                        new Reference(3, Kind.MAIL, 900));
    }

    @Test
    void stripsReferencesToIdsNoToolReturned() {
        ReplyReferences result = ReplyReferences.resolve(
                "Invented [[mail:999]] and [[att:1]], real [[mail:812]].", MAILS, ATTACHMENTS);

        assertThat(result.text()).isEqualTo("Invented and, real [1].");
        assertThat(result.references()).containsExactly(new Reference(1, Kind.MAIL, 812));
    }

    @Test
    void checksEachIdAgainstItsOwnKind() {
        ReplyReferences result = ReplyReferences.resolve("[[att:812]] [[mail:3301]]", MAILS, ATTACHMENTS);

        assertThat(result.text()).isEmpty();
        assertThat(result.references()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "[[mail:]]",
        "[[mail:abc]]",
        "[[mail:-812]]",
        "[[mail:0]]",
        "[[mail:812abc]]",
        "[[mail:8 12]]",
        "[[mail:1.5]]",
        "[[mail:99999999999999999999999]]",
        "[[att:]]"
    })
    void stripsMalformedReferences(String citation) {
        ReplyReferences result = ReplyReferences.resolve("Before " + citation + " after", MAILS, ATTACHMENTS);

        assertThat(result.text()).isEqualTo("Before after");
        assertThat(result.references()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"[[note:812]]", "[[mail:812]", "[mail:812]", "[[mail 812]]", "mail:812"})
    void leavesTextThatIsNotACitationUntouched(String text) {
        ReplyReferences result = ReplyReferences.resolve(text, MAILS, ATTACHMENTS);

        assertThat(result.text()).isEqualTo(text);
        assertThat(result.references()).isEmpty();
    }

    @Test
    void toleratesCaseAndSpacesInsideTheCitation() {
        ReplyReferences result = ReplyReferences.resolve("See [[ MAIL : 812 ]] and [[Att:3301]]", MAILS, ATTACHMENTS);

        assertThat(result.text()).isEqualTo("See [1] and [2]");
        assertThat(result.references())
                .containsExactly(new Reference(1, Kind.MAIL, 812), new Reference(2, Kind.ATTACHMENT, 3301));
    }

    @Test
    void duplicateReferencesShareOneNumber() {
        ReplyReferences result = ReplyReferences.resolve(
                "[[mail:812]] then [[att:3301]] and again [[mail:812]][[mail:812]]", MAILS, ATTACHMENTS);

        assertThat(result.text()).isEqualTo("[1] then [2] and again [1][1]");
        assertThat(result.references())
                .containsExactly(new Reference(1, Kind.MAIL, 812), new Reference(2, Kind.ATTACHMENT, 3301));
    }

    @Test
    void sameIdAsMailAndAttachmentAreDifferentReferences() {
        ReplyReferences result =
                ReplyReferences.resolve("[[mail:812]] [[att:812]]", Set.of(812L), Set.of(812L));

        assertThat(result.text()).isEqualTo("[1] [2]");
        assertThat(result.references())
                .containsExactly(new Reference(1, Kind.MAIL, 812), new Reference(2, Kind.ATTACHMENT, 812));
    }

    @Test
    void keepsAReplyWithoutCitationsAsItIs() {
        String reply = "No emails match. Try \"electricidad\" instead of \"luz\" [1].";

        ReplyReferences result = ReplyReferences.resolve(reply, MAILS, ATTACHMENTS);

        assertThat(result.text()).isEqualTo(reply);
        assertThat(result.references()).isEmpty();
    }

    @Test
    void keepsLineBreaksAroundStrippedCitations() {
        ReplyReferences result =
                ReplyReferences.resolve("Line one [[mail:1]]\nLine two [[mail:812]]", MAILS, ATTACHMENTS);

        assertThat(result.text()).isEqualTo("Line one\nLine two [1]");
    }

    @Test
    void treatsReplacementCharactersLiterally() {
        ReplyReferences result = ReplyReferences.resolve("Cost $1 \\ [[mail:812]]", MAILS, ATTACHMENTS);

        assertThat(result.text()).isEqualTo("Cost $1 \\ [1]");
    }

    @Test
    void referencesAreImmutable() {
        ReplyReferences result = ReplyReferences.resolve("[[mail:812]]", MAILS, ATTACHMENTS);

        List<Reference> references = result.references();
        Reference extra = new Reference(2, Kind.MAIL, 900);
        assertThatThrownBy(() -> references.add(extra)).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void rejectsReferencesNotNumberedFromOne() {
        List<Reference> references = List.of(new Reference(2, Kind.MAIL, 812));

        assertThatThrownBy(() -> new ReplyReferences("[2]", references))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsInvalidReference() {
        assertThatThrownBy(() -> new Reference(0, Kind.MAIL, 812)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Reference(1, Kind.MAIL, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Reference(1, null, 812)).isInstanceOf(NullPointerException.class);
    }
}
