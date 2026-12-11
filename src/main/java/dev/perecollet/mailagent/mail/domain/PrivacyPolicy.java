package dev.perecollet.mailagent.mail.domain;

import java.util.Collection;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

/**
 * Decides whether an email is protected (design D6): its content, sender and subject are never sent to the Claude
 * API, which only sees id, date and account (design §7.1).
 *
 * <p>An address is protected when it is one of the excluded addresses, or its domain is an excluded domain or a
 * subdomain of one. An email is protected when its sender is protected or, for an email the user sent, when any
 * {@code To} or {@code Cc} recipient is. A protected recipient of an incoming email does not protect it, and an
 * email without a sender is not protected.
 *
 * <p>Configured entries are normalized: lowercase, trimmed, blanks skipped; domains also lose a leading
 * {@code @} or {@code *.} and a trailing dot, so {@code @Bank.example}, {@code *.bank.example} and
 * {@code bank.example.} all mean {@code bank.example}. A domain entry with {@code @} or an address entry without
 * it is rejected. Immutable and thread-safe.
 */
public final class PrivacyPolicy {

    private final Set<String> excludedDomains;
    private final Set<String> excludedAddresses;

    /**
     * @throws IllegalArgumentException if a domain entry contains {@code @} or an address entry lacks it: a
     *         misconfigured list fails startup instead of silently protecting nothing. The message names the list,
     *         never the entry.
     */
    public PrivacyPolicy(Collection<String> excludedDomains, Collection<String> excludedAddresses) {
        this.excludedDomains = normalize(excludedDomains, PrivacyPolicy::normalizeDomain);
        this.excludedAddresses = normalize(excludedAddresses, PrivacyPolicy::normalizeAddress);
        if (this.excludedDomains.stream().anyMatch(domain -> domain.contains("@"))) {
            throw new IllegalArgumentException(
                    "mailagent.privacy.excluded-domains: an entry is not a domain (it contains '@')");
        }
        if (this.excludedAddresses.stream().anyMatch(address -> !address.contains("@"))) {
            throw new IllegalArgumentException(
                    "mailagent.privacy.excluded-addresses: an entry is not an address (it has no '@')");
        }
    }

    /** Whether a bare {@code local@domain} address is protected. Null or blank is not. */
    public boolean isProtected(String address) {
        if (address == null || address.isBlank()) {
            return false;
        }
        String normalized = normalizeAddress(address);
        if (excludedAddresses.contains(normalized)) {
            return true;
        }
        int at = normalized.lastIndexOf('@');
        if (at < 0) {
            return false;
        }
        String domain = stripTrailingDot(normalized.substring(at + 1));
        return excludedDomains.stream()
                .anyMatch(excluded -> domain.equals(excluded) || domain.endsWith("." + excluded));
    }

    /** Inbound: the sender decides. Outbound: any {@code To} or {@code Cc} recipient does. */
    public boolean isProtected(Participants participants) {
        Objects.requireNonNull(participants, "participants");
        if (participants.outbound()) {
            return participants.to().stream().anyMatch(this::isProtected)
                    || participants.cc().stream().anyMatch(this::isProtected);
        }
        return isProtected(participants.from());
    }

    /**
     * The normalized excluded domains, so a query adapter can evaluate {@link #isProtected(Participants)} in the
     * database (design D6). Never log them.
     */
    public Set<String> excludedDomains() {
        return excludedDomains;
    }

    /** The normalized excluded addresses; see {@link #excludedDomains()}. Never log them. */
    public Set<String> excludedAddresses() {
        return excludedAddresses;
    }

    /** Whether nothing is protected: no excluded domain and no excluded address. */
    public boolean isEmpty() {
        return excludedDomains.isEmpty() && excludedAddresses.isEmpty();
    }

    /** Counts only: the lists themselves are personal data and must not reach the logs. */
    @Override
    public String toString() {
        return "PrivacyPolicy[excludedDomains=%d, excludedAddresses=%d]"
                .formatted(excludedDomains.size(), excludedAddresses.size());
    }

    private static Set<String> normalize(Collection<String> entries, UnaryOperator<String> normalizer) {
        if (entries == null) {
            return Set.of();
        }
        return entries.stream()
                .filter(Objects::nonNull)
                .map(normalizer)
                .filter(entry -> !entry.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
    }

    private static String normalizeAddress(String address) {
        return address.strip().toLowerCase(Locale.ROOT);
    }

    private static String normalizeDomain(String domain) {
        String normalized = domain.strip().toLowerCase(Locale.ROOT);
        if (normalized.startsWith("@")) {
            normalized = normalized.substring(1);
        } else if (normalized.startsWith("*.")) {
            normalized = normalized.substring(2);
        }
        return stripTrailingDot(normalized);
    }

    private static String stripTrailingDot(String domain) {
        return domain.endsWith(".") ? domain.substring(0, domain.length() - 1) : domain;
    }
}
