package dev.perecollet.mailagent.agent.domain;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * Prices of one model in USD per million tokens, cache reads and cache writes included.
 */
public record ModelPricing(
        BigDecimal inputPerMillion,
        BigDecimal outputPerMillion,
        BigDecimal cacheReadPerMillion,
        BigDecimal cacheWritePerMillion) {

    public ModelPricing {
        requireNonNegative(inputPerMillion, "inputPerMillion");
        requireNonNegative(outputPerMillion, "outputPerMillion");
        requireNonNegative(cacheReadPerMillion, "cacheReadPerMillion");
        requireNonNegative(cacheWritePerMillion, "cacheWritePerMillion");
    }

    private static void requireNonNegative(BigDecimal price, String name) {
        Objects.requireNonNull(price, name);
        if (price.signum() < 0) {
            throw new IllegalArgumentException(name + " must not be negative: " + price);
        }
    }
}
