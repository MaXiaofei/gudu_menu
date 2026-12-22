package com.gudu.xsd.modules.dish.knowledge;

import cn.dev33.satoken.stp.StpUtil;

import com.gudu.xsd.common.R;
import com.gudu.xsd.common.security.RequireAdmin;

import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/dish/vector/migration")
public class RecipeMigrationController {
    private final RecipeMigration migration;

    public RecipeMigrationController(RecipeMigration migration) {
        this.migration = migration;
    }

    @PostMapping
    @RequireAdmin
    public R<?> operate(@RequestBody Map<String, Object> request) {
        long operator = StpUtil.getLoginIdAsLong();
        Object op = request.get("operation");
        if (!(op instanceof String operation)) throw new IllegalArgumentException("操作无效");
        Set<String> keys =
                switch (operation) {
                    case "scopes" -> Set.of("operation");
                    case "plan", "status", "resume", "release" -> Set.of("operation", "id");
                    case "confirm" -> Set.of("operation", "id", "token", "attempts", "nano");
                    default -> throw new IllegalArgumentException("操作无效");
                };
        if (!request.keySet().equals(keys)) throw new IllegalArgumentException("参数无效");
        String id = request.get("id") instanceof String s ? s : null;
        if (!operation.equals("scopes") && (id == null || !id.matches("[0-9a-f-]{36}")))
            throw new IllegalArgumentException("计划无效");
        return R.ok(
                switch (operation) {
                    case "scopes" -> migration.scopes(operator);
                    case "plan" -> migration.plan(operator, id);
                    case "status" -> migration.status(operator, id);
                    case "resume" -> migration.resume(operator, id);
                    case "release" -> migration.release(operator, id);
                    case "confirm" -> {
                        if (!(request.get("token") instanceof String token)
                                || !(request.get("attempts") instanceof Integer attempts)
                                || !(request.get("nano") instanceof Number nano)
                                || !(nano instanceof Integer || nano instanceof Long))
                            throw new IllegalArgumentException("凭证或额度无效");
                        yield migration.confirm(operator, id, token, attempts, nano.longValue());
                    }
                    default -> throw new IllegalArgumentException();
                });
    }
}
