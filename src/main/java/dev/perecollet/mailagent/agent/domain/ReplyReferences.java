package dev.perecollet.mailagent.agent.domain;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The model's final answer with its email and attachment citations resolved (design §9).
 *
 * <p>The model cites emails as {@code [[mail:ID]]} and attachments as {@code [[att:ID]]}. {@link #resolve} replaces
 * each citation of an id that a tool returned in the same run with a numbered marker such as {@code [1]}, and
 * strips every other citation (unknown id, non-numeric or out-of-range id), so the model cannot make references up.
 * Repeated citations of the same email or attachment share one number. Text that is not a citation, such as
 * {@code [[note:1]]} or an unclosed {@code [[mail:1}, is left as it is.
 *
 * @param text       the answer with citations replaced by numbered markers or removed
 * @param references the accepted references, in order of first appearance; numbered from 1 without gaps
 */
public record ReplyReferences(String text, List<Reference> references) {

    /** What a reference points to. */
    public enum Kind {
        MAIL,
        ATTACHMENT
    }

    /**
     * One accepted reference.
     *
     * @param number the number shown in the text as {@code [number]}
     * @param kind   email or attachment
     * @param id     the email or attachment id returned by a tool
     */
    public record Reference(int number, Kind kind, long id) {

        public Reference {
            if (number < 1) {
                throw new IllegalArgumentException("number must be positive: " + number);
            }
            Objects.requireNonNull(kind, "kind");
            if (id < 1) {
                throw new IllegalArgumentException("id must be positive: " + id);
            }
        }
    }

    /** {@code [[mail:...]]} or {@code [[att:...]]}, tolerating case and spaces; the id is checked afterwards. */
    private static final Pattern CITATION =
            Pattern.compile("[ \\t]*\\[\\[\\s*(mail|att)\\s*:\\s*([^\\[\\]]*?)\\s*\\]\\]", Pattern.CASE_INSENSITIVE);

    private static final Pattern DIGITS = Pattern.compile("\\d{1,18}");

    public ReplyReferences {
        Objects.requireNonNull(text, "text");
        references = List.copyOf(references);
        for (int i = 0; i < references.size(); i++) {
            if (references.get(i).number() != i + 1) {
                throw new IllegalArgumentException("references must be numbered from 1 without gaps");
            }
        }
    }

    /**
     * Resolves the citations in {@code reply}.
     *
     * @param reply         the model's final answer
     * @param mailIds       ids of the emails returned by a tool in this run
     * @param attachmentIds ids of the attachments returned by a tool in this run
     */
    public static ReplyReferences resolve(String reply, Set<Long> mailIds, Set<Long> attachmentIds) {
        Objects.requireNonNull(reply, "reply");
        Objects.requireNonNull(mailIds, "mailIds");
        Objects.requireNonNull(attachmentIds, "attachmentIds");

        Map<Key, Reference> accepted = new LinkedHashMap<>();
        Matcher matcher = CITATION.matcher(reply);
        StringBuilder text = new StringBuilder(reply.length());
        while (matcher.find()) {
            Kind kind = matcher.group(1).toLowerCase(Locale.ROOT).equals("mail") ? Kind.MAIL : Kind.ATTACHMENT;
            Long id = parseId(matcher.group(2));
            Set<Long> allowed = kind == Kind.MAIL ? mailIds : attachmentIds;
            String replacement = "";
            if (id != null && allowed.contains(id)) {
                Reference reference = accepted.computeIfAbsent(
                        new Key(kind, id), key -> new Reference(accepted.size() + 1, key.kind(), key.id()));
                String leadingSpace = matcher.group().startsWith("[") ? "" : " ";
                replacement = leadingSpace + "[" + reference.number() + "]";
            }
            matcher.appendReplacement(text, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(text);
        return new ReplyReferences(text.toString(), new ArrayList<>(accepted.values()));
    }

    /** The id as a positive {@code long}, or {@code null} if it is not one. */
    private static Long parseId(String raw) {
        if (!DIGITS.matcher(raw).matches()) {
            return null;
        }
        long id = Long.parseLong(raw);
        return id > 0 ? id : null;
    }

    private record Key(Kind kind, long id) {}
}
