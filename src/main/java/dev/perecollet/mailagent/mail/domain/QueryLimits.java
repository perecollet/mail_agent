package dev.perecollet.mailagent.mail.domain;

import java.time.LocalDate;

/** Limits shared by the query criteria (design §7): every list result is bounded. */
public final class QueryLimits {

    /** Results returned when the caller gives no limit. */
    public static final int DEFAULT_LIMIT = 10;

    /** Largest limit a caller may ask for. */
    public static final int MAX_LIMIT = 25;

    private QueryLimits() {
    }

    /** {@code null} → {@link #DEFAULT_LIMIT}; otherwise it must be in {@code 1..MAX_LIMIT}. */
    static int limit(Integer value, String name) {
        if (value == null) {
            return DEFAULT_LIMIT;
        }
        if (value < 1 || value > MAX_LIMIT) {
            throw new IllegalArgumentException("%s must be between 1 and %d".formatted(name, MAX_LIMIT));
        }
        return value;
    }

    /** Trimmed text, or {@code null} when it is null or blank. */
    static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    static void requireOrdered(LocalDate since, LocalDate until) {
        if (since != null && until != null && since.isAfter(until)) {
            throw new IllegalArgumentException("since must not be after until");
        }
    }
}
