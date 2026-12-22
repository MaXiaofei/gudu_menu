package com.gudu.xsd.prode2e;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import java.util.Map;

/** 仅验证拒绝非法参数的契约，不创建批次或发送模型请求。 */
class GuduProdE2ECoverageRecipeMigrationTest extends ProdE2EBase {
    @Test
    void rejectsUnknownMigrationParameters() {
        var response =
                post(
                        loginAdmin(),
                        "/dish/vector/migration",
                        Map.of("operation", "scopes", "familyId", -1));
        assertThat(response.get("code").asInt()).isNotZero();
    }
}
