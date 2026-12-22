package com.gudu.xsd.prode2e;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import java.util.Map;

class GuduProdE2ECoverageFamilyConsentTest extends ProdE2EBase {
    @Test
    void currentFamilyConsentContract() {
        String token = loginAdmin();
        String path = "/family/current/recipe-index-consent";
        var response = get(token, path);
        assertThat(response.get("code").asInt()).isZero();
        assertThat(response.get("data").has("noticeVersion")).isTrue();
        assertThat(
                        put(
                                        token,
                                        path,
                                        Map.of(
                                                "confirmation",
                                                "invalid",
                                                "noticeVersion",
                                                "invalid",
                                                "durationDays",
                                                30))
                                .get("code")
                                .asInt())
                .isNotZero();
        assertThat(
                        exchange(
                                        token,
                                        path,
                                        org.springframework.http.HttpMethod.DELETE,
                                        Map.of("version", -1),
                                        null)
                                .get("code")
                                .asInt())
                .isNotZero();
    }
}
