package dev.perecollet.mailagent.agent.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CostCalculatorTest {

    private static final String HAIKU = "claude-haiku-4-5";
    private static final String SONNET = "claude-sonnet-4-5";

    // Per million tokens: input, output, cache read, cache write
    private static final ModelPricing HAIKU_PRICES = pricing("1.00", "5.00", "0.10", "1.25");
    private static final ModelPricing SONNET_PRICES = pricing("3.00", "15.00", "0.30", "3.75");

    private final CostCalculator calculator =
            new CostCalculator(Map.of(HAIKU, HAIKU_PRICES, SONNET, SONNET_PRICES));

    @Test
    void pricesInputAndOutputTokensPerMillion() {
        BigDecimal cost = calculator.cost(HAIKU, new TokenUsage(1_000_000, 200_000, 0, 0));

        assertThat(cost).isEqualByComparingTo("2.00");
    }

    @Test
    void pricesCacheReadsAndWritesSeparately() {
        BigDecimal cost = calculator.cost(HAIKU, new TokenUsage(0, 0, 1_000_000, 1_000_000));

        assertThat(cost).isEqualByComparingTo("1.35");
    }

    @Test
    void addsEveryKindOfTokenOfATypicalCall() {
        // 1,200 uncached input, 350 output, 4,000 read from cache, 500 written to cache
        TokenUsage usage = new TokenUsage(1_200, 350, 4_000, 500);

        // 0.0012 + 0.00175 + 0.0004 + 0.000625
        assertThat(calculator.cost(HAIKU, usage)).isEqualByComparingTo("0.003975");
        // 0.0036 + 0.00525 + 0.0012 + 0.001875
        assertThat(calculator.cost(SONNET, usage)).isEqualByComparingTo("0.011925");
    }

    @Test
    void hasTheScaleOfTheCostColumn() {
        BigDecimal cost = calculator.cost(HAIKU, new TokenUsage(1, 0, 0, 0));

        assertThat(cost.scale()).isEqualTo(CostCalculator.COST_SCALE);
        assertThat(cost).isEqualByComparingTo("0.000001");
    }

    @Test
    void roundsHalfUpToSixDecimals() {
        // 3 cache-read tokens at 0.10 / MTok = 0.0000003 → 0.000000; 5 → 0.0000005 → 0.000001
        assertThat(calculator.cost(HAIKU, new TokenUsage(0, 0, 3, 0))).isEqualByComparingTo("0");
        assertThat(calculator.cost(HAIKU, new TokenUsage(0, 0, 5, 0))).isEqualByComparingTo("0.000001");
    }

    @Test
    void costsNothingWithoutTokens() {
        assertThat(calculator.cost(HAIKU, TokenUsage.ZERO)).isEqualByComparingTo("0");
    }

    @Test
    void rejectsAModelWithoutPrices() {
        assertThat(calculator.supports("claude-unknown")).isFalse();
        assertThatIllegalArgumentException()
                .isThrownBy(() -> calculator.cost("claude-unknown", TokenUsage.ZERO))
                .withMessageContaining("claude-unknown");
    }

    @Test
    void supportsTheConfiguredModels() {
        assertThat(calculator.supports(HAIKU)).isTrue();
        assertThat(calculator.supports(SONNET)).isTrue();
    }

    @Test
    void copiesThePriceTable() {
        Map<String, ModelPricing> prices = new HashMap<>(Map.of(HAIKU, HAIKU_PRICES));
        CostCalculator copy = new CostCalculator(prices);

        prices.put(SONNET, SONNET_PRICES);

        assertThat(copy.supports(SONNET)).isFalse();
    }

    @Test
    void rejectsAnEmptyPriceTable() {
        assertThatIllegalArgumentException().isThrownBy(() -> new CostCalculator(Map.of()));
    }

    @Test
    void rejectsABlankModelName() {
        assertThatIllegalArgumentException().isThrownBy(() -> new CostCalculator(Map.of(" ", HAIKU_PRICES)));
    }

    @Test
    void rejectsNegativePrices() {
        assertThatIllegalArgumentException().isThrownBy(() -> pricing("-1", "5", "0.1", "1.25"));
    }

    @Test
    void rejectsMissingPrices() {
        assertThatNullPointerException()
                .isThrownBy(() -> new ModelPricing(BigDecimal.ONE, null, BigDecimal.ONE, BigDecimal.ONE));
    }

    private static ModelPricing pricing(String input, String output, String cacheRead, String cacheWrite) {
        return new ModelPricing(
                new BigDecimal(input), new BigDecimal(output), new BigDecimal(cacheRead), new BigDecimal(cacheWrite));
    }
}
