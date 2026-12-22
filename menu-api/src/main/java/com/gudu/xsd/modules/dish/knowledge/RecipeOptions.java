package com.gudu.xsd.modules.dish.knowledge;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;

/** 默认关闭付费路径。凭据不得参与配置的 toString 或健康检查输出。 */
@Component
class RecipeOptions {
    @Value("${gudu.recipe.enabled:false}")
    boolean enabled;

    @Value("${gudu.recipe.read:false}")
    boolean read;

    @Value("${gudu.recipe.isolated:false}")
    boolean isolated;

    @Value("${gudu.recipe.api-key:}")
    String key;

    @Value("${gudu.recipe.month-yuan:0}")
    BigDecimal monthly;

    @Value("${gudu.recipe.nano-per-token:0}")
    long rate;

    @Value("${gudu.recipe.minimum-score:1.0}")
    double minimum;

    @Value("${gudu.ai.budget.daily-yuan:20}")
    BigDecimal daily;

    @Value("${gudu.recipe.max-chunks:0}")
    int maxChunks;

    @Value("${gudu.recipe.release-batch:}")
    String releaseBatch;

    @Value("${gudu.recipe.capacity-db-identity:}")
    String capacityIdentity;

    @Value("${gudu.recipe.capacity-free-bytes:0}")
    long capacityFree;

    @Value("${gudu.recipe.capacity-expires-ms:0}")
    long capacityExpires;

    @Value("${gudu.recipe.business-db-identity:}")
    String businessIdentity;

    @Value("${gudu.recipe.business-free-bytes:0}")
    long businessFree;

    boolean approved(String id) {
        if (id == null || releaseBatch == null || releaseBatch.isBlank()) return false;
        var ids = java.util.Arrays.stream(releaseBatch.split(",", -1)).map(String::trim).toList();
        return ids.stream()
                        .allMatch(
                                s ->
                                        s.matches(
                                                "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))
                && ids.contains(id);
    }

    boolean ready() {
        return enabled
                && key != null
                && !key.isBlank()
                && monthly != null
                && monthly.signum() > 0
                && monthly.compareTo(BigDecimal.valueOf(20)) <= 0
                && rate >= 150
                && rate <= 1_000_000
                && Double.isFinite(minimum)
                && minimum >= 0
                && minimum <= 1;
    }
}
