package com.gudu.xsd.modules.family.interfaces;

import cn.dev33.satoken.stp.StpUtil;

import com.fasterxml.jackson.databind.JsonNode;
import com.gudu.xsd.common.BizException;
import com.gudu.xsd.common.R;
import com.gudu.xsd.common.security.TenantSession;
import com.gudu.xsd.modules.family.application.FamilyRecipeConsentApi;

import lombok.RequiredArgsConstructor;

import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/family/current/recipe-index-consent")
@RequiredArgsConstructor
public class FamilyRecipeConsentController {
    private final FamilyRecipeConsentApi consent;

    public record Confirm(String confirmation, String noticeVersion, int durationDays) {}

    public record Revoke(long version) {}

    static void requireFields(JsonNode request, String... fields) {
        if (request == null || !request.isObject() || request.size() != fields.length)
            throw new BizException("请求字段无效");
        for (String field : fields)
            if (!request.hasNonNull(field)) throw new BizException("请求字段无效");
    }

    private long family() {
        Long id = TenantSession.familyId();
        if (id == null) throw BizException.notFound("家庭不存在");
        return id;
    }

    @GetMapping
    public R<FamilyRecipeConsentApi.Notice> notice() {
        return R.ok(consent.notice(family(), StpUtil.getLoginIdAsLong(), StpUtil.getTokenValue()));
    }

    @PutMapping
    public R<Void> confirm(@RequestBody JsonNode request) {
        requireFields(request, "confirmation", "noticeVersion", "durationDays");
        if (!request.get("confirmation").isTextual()
                || !request.get("noticeVersion").isTextual()
                || !request.get("durationDays").isInt()) throw new BizException("确认格式无效");
        consent.grant(
                family(),
                StpUtil.getLoginIdAsLong(),
                StpUtil.getTokenValue(),
                request.get("confirmation").asText(),
                request.get("noticeVersion").asText(),
                request.get("durationDays").asInt());
        return R.ok(null);
    }

    @DeleteMapping
    public R<Void> revoke(@RequestBody JsonNode request) {
        requireFields(request, "version");
        if (!request.get("version").isIntegralNumber()
                || !request.get("version").canConvertToLong()) throw new BizException("版本无效");
        consent.revoke(family(), StpUtil.getLoginIdAsLong(), request.get("version").asLong());
        return R.ok(null);
    }
}
