package dev.perecollet.mailagent.agent.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Map;
import java.util.Objects;

/**
 * Computes the USD cost of Claude API usage from configurable per-model prices.
 *
 * <p>Each kind of token (input, output, cache read, cache write) is priced separately. The result has six decimals,
 * the scale of {@code agent_run.cost_usd}, rounded half up.
 */
public final class CostCalculator {

    /** Scale of {@code agent_run.cost_usd} ({@code numeric(10, 6)}). */
    public static final int COST_SCALE = 6;

    private static final BigDecimal ONE_MILLION = BigDecimal.valueOf(1_000_000);

    private final Map<String, ModelPricing> pricingByModel;

    public CostCalculator(Map<String, ModelPricing> pricingByModel) {
        Objects.requireNonNull(pricingByModel, "pricingByModel");
        if (pricingByModel.isEmpty()) {
            throw new IllegalArgumentException("At least one model must have prices");
        }
        pricingByModel.forEach((model, pricing) -> {
            if (model == null || model.isBlank()) {
                throw new IllegalArgumentException("Model names must not be blank");
            }
            Objects.requireNonNull(pricing, "pricing of " + model);
        });
        this.pricingByModel = Map.copyOf(pricingByModel);
    }

    /** Whether prices are configured for {@code model}; a run must not start with a model it cannot price. */
    public boolean supports(String model) {
        return pricingByModel.containsKey(model);
    }

    /**
     * Cost of {@code usage} on {@code model}.
     *
     * @throws IllegalArgumentException if no prices are configured for {@code model}
     */
    public BigDecimal cost(String model, TokenUsage usage) {
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(usage, "usage");
        ModelPricing pricing = pricingByModel.get(model);
        if (pricing == null) {
            throw new IllegalArgumentException("No prices configured for model " + model);
        }
        BigDecimal perMillion = price(usage.inputTokens(), pricing.inputPerMillion())
                .add(price(usage.outputTokens(), pricing.outputPerMillion()))
                .add(price(usage.cacheReadTokens(), pricing.cacheReadPerMillion()))
                .add(price(usage.cacheWriteTokens(), pricing.cacheWritePerMillion()));
        return perMillion.divide(ONE_MILLION, COST_SCALE, RoundingMode.HALF_UP);
    }

    private static BigDecimal price(long tokens, BigDecimal pricePerMillion) {
        return BigDecimal.valueOf(tokens).multiply(pricePerMillion);
    }
}
