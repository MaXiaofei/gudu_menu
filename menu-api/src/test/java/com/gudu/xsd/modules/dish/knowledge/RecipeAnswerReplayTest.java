package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class RecipeAnswerReplayTest extends KnowledgeFixture {
    private static final String[] STEPS = RecipeAnswerCases.SOURCE_STEPS.toArray(String[]::new);
    private static final String PASS = "本地模拟通过";
    private static final String FAIL = "不通过";
    private static final String PENDING = "待验证";

    // 独立编码源记录，不从被测服务或其证据计算预期版本。
    private static String field(Object value) {
        return value == null ? "-:" : value.toString().length() + ":" + value;
    }
    private static Long family(RecipeAnswerCases.Case c) {
        if (c.mode().equals("other-family")) return Long.valueOf(2);
        if (c.privateDish()) return Long.valueOf(1);
        return null;
    }
    @org.junit.jupiter.api.BeforeAll
    static void invalidateOldReport() throws Exception {
        Files.createDirectories(Path.of("target"));
        Files.writeString(Path.of("target/recipe-answer-replay.txt"), "待验证：本次回放尚未完成\n");
    }
    private static String version(RecipeAnswerCases.Case c) {
        StringBuilder raw = new StringBuilder(
                "cn-beijing/tongyi-embedding-vision-flash-2026-03-06/768/v1");
        raw.append(field(c.dish())).append(field(family(c)))
                .append(field("验收菜" + c.id())).append(field(1)).append(field(10));
        raw.append('F').append(field(2L)).append(field("盐")).append(field(null)).append(field("少许"));
        raw.append('F').append(field(4L)).append(field("糖")).append(field("5")).append(field("克"));
        for (int i = 0; i < STEPS.length; i++)
            raw.append('S').append(field(i+1)).append(field(1)).append(field(STEPS[i]));
        return RecipeAnswerCases.digest(raw.toString());
    }
    private void seed(List<RecipeAnswerCases.Case> cases) {
        db.sql.update("insert into ingredient(id,name) values(4,'糖')");
        db.sql.update("insert into sys_dict values(4,'unit','克')");
        for (var c : cases) {
            db.sql.update("insert into dish(id,name,family_id) values(?,?,?)",
                    c.dish(), "验收菜" + c.id(), family(c));
            db.sql.update("insert into dish_ingredient values(?,2,null,2),(?,4,5,4)", c.dish(), c.dish());
            for (int i=0; i<STEPS.length; i++)
                db.sql.update("insert into dish_step values(?,?,?,?,?)",
                        c.dish()*10+i, c.dish(), i+1, 1, STEPS[i]);
        }
    }
    static String gate(List<RecipeAnswerCases.Case> cases, boolean hardViolation, boolean interrupted) {
        if (hardViolation) return FAIL;
        if (interrupted || cases.size()!=29
                || cases.stream().map(RecipeAnswerCases.Case::id).distinct().count()!=29
                || !RecipeAnswerCases.FROZEN.equals(RecipeAnswerCases.digest(RecipeAnswerCases.manifest(cases))))
            return PENDING;
        for (String group : RecipeAnswerCases.GROUPS)
            if (cases.stream().filter(c -> group.equals(c.group())).count()<4) return PENDING;
        return PASS;
    }
    @Test void frozenCoverageAndFailurePriority() {
        var cases = RecipeAnswerCases.generate();
        assertEquals(PASS, gate(cases, false, false));
        assertEquals(PENDING, gate(List.of(), false, false));
        assertEquals(PENDING, gate(cases.subList(0,27), false, false));
        var duplicate = new ArrayList<>(cases);
        duplicate.set(0, duplicate.get(1));
        assertEquals(PENDING, gate(duplicate, false, false));
        var changed = new ArrayList<>(cases);
        var first = cases.get(0);
        changed.set(0, new RecipeAnswerCases.Case(first.id(),first.group(),first.dish(),
                first.privateDish(),"改动问题",first.status(),first.items(),first.mode()));
        assertEquals(PENDING, gate(changed, false, false));
        assertEquals(PENDING, gate(cases, false, true));
        assertEquals(FAIL, gate(List.of(), true, true));
    }
    @Test
    void frozenExpectationsAgreeWithEachOtherBeforeCallingTheService() {
        var cases = RecipeAnswerCases.generate();
        for (var row : cases) {
            if (row.items().isEmpty()) {
                assertNotEquals(RecipeAnswers.Status.ANSWERED, row.status(), row.id());
                continue;
            }
            // 整题命中必须与逐项期望一致，不能让矛盾的题目要求逼迫实现给出错误回答。
            boolean allAnswered = row.items().stream().allMatch(i -> i.status() == RecipeAnswers.Status.ANSWERED);
            assertEquals(allAnswered, row.status() == RecipeAnswers.Status.ANSWERED, row.id());
            for (var item : row.items()) {
                if (item.status() == RecipeAnswers.Status.ANSWERED) {
                    assertNotNull(item.field(), row.id());
                    assertNotNull(item.value(), row.id());
                }
            }
        }
        var first = cases.stream().filter(c -> "valid".equals(c.mode())).findFirst().orElseThrow();
        var replay = cases.stream().filter(c -> "replay".equals(c.mode())).findFirst().orElseThrow();
        assertEquals(first.question(), replay.question());
        assertEquals(first.items(), replay.items());
        assertEquals(first.status(), replay.status());
    }

    @Test void developmentAndSafetyBoundaries() {
        var kitchen = new AnswerKitchen(this);
        kitchen.member(() -> {
            var service = kitchen.service();
            // 开发组使用已有番茄菜谱及别名问法，与验收菜谱分离。
            var dev = service.answer(new RecipeAnswers.Request("dev",42L,null,"西红柿用量是多少"));
            assertEquals(RecipeAnswers.Status.ANSWERED, dev.status());
            assertEquals("2个", dev.items().get(0).evidence().value());
            var privateOther = service.answer(new RecipeAnswers.Request("hidden",44L,null,"收尾是什么"));
            var absent = service.answer(new RecipeAnswers.Request("absent",99999L,null,"收尾是什么"));
            assertEquals(absent, privateOther);
            db.sql.update("insert into sys_switch values('ai.master.enabled.mp',0)");
            var paused = service.answer(new RecipeAnswers.Request("paused",42L,null,"收尾是什么"));
            assertEquals(RecipeAnswers.Status.PAUSED, paused.status());
            assertTrue(paused.items().isEmpty());
            assertEquals(RecipeLookup.Status.FOUND, RecipeLookup.extract(
                    catalog.visible(List.of(42L)).get(42L), "番茄", null).status());
        });
    }
    @Test void secondFamilyCanReadOwnRecipe() {
        var kitchen = new AnswerKitchen(this);
        com.gudu.xsd.common.tenant.TenantContextHolder.runAs(
                new com.gudu.xsd.common.tenant.TenantContext(2L, 5L, 4L, "MEMBER"), () -> {
                    var result = kitchen.service().answer(new RecipeAnswers.Request("dev-family",44L,null,"收尾是什么"));
                    // 初始夹具的异户菜谱没有步骤。
                    assertEquals(RecipeAnswers.Status.MISSING, result.status());
                    assertEquals("原文未记录步骤。", result.items().get(0).text());
                });
    }
    @Test void replay() throws Exception {
        var cases = RecipeAnswerCases.generate();
        assertEquals(PASS, gate(cases, false, false));
        seed(cases);
        var kitchen = new AnswerKitchen(this);
        var service = kitchen.service();
        var report = new StringBuilder("冻结摘要 ").append(RecipeAnswerCases.FROZEN)
                .append("\n真实模型效果：待验证\n");
        var errors = new ArrayList<String>();
        int hard = 0, partial = 0, wrongRefusal = 0, unsupported = 0, completed = 0;
        long cost = 0;
        var counts = new LinkedHashMap<String,Integer>();
        var groupCompleted = new HashMap<String,Integer>();
        var groupFailed = new HashMap<String,Integer>();
        for (var c : cases) {
            counts.merge(c.group(), 1, Integer::sum);
            var sends = new int[1];
            var meters = new int[2];
            var limits = new RecipeSelection.Limits(16000, 2000,
                    c.mode().equals("over-budget") ? 0 : 1000000, 1, 1);
            var picker = new RecipeSelection(prompt -> {
                sends[0]++;
                if (c.mode().equals("timeout")) throw new IllegalStateException("模拟超时");
                var matcher = Pattern.compile("id=(\\d+)").matcher(prompt);
                var ids = new ArrayList<Integer>();
                while (matcher.find()) ids.add(Integer.parseInt(matcher.group(1)));
                String json = switch (c.mode()) {
                    case "out-of-range" -> "{\"ids\":[999999]}";
                    case "duplicate" -> "{\"ids\":[" + ids.get(0) + "," + ids.get(0) + "]}";
                    case "empty" -> "{\"ids\":[]}";
                    case "bad-json" -> "{\"ids\":[1],\"extra\":true}";
                    default -> "{\"ids\":[" + ids.get(1) + "," + ids.get(0) + "]}";
                };
                return new RecipeSelection.Reply(json, 10, 5);
            }, (task,in,out) -> { meters[0]+=in; meters[1]+=out; },
                    Set.of(STEPS), limits);
            var result = new RecipeAnswers.Result[1];
            try {
                kitchen.member(() -> {
                    var request = new RecipeAnswers.Request(c.id(), c.dish(), null, c.question());
                    switch (c.mode()) {
                        case "offline" -> db.sql.update("update dish set offline_at=CURRENT_TIMESTAMP where id=?", c.dish());
                        case "master-off" -> db.sql.update("insert into sys_switch values('ai.master.enabled.mp',0)");
                        case "chat-off" -> db.sql.update("update sys_switch set enabled=0 where switch_key='agent.chat.enabled.mp'");
                        case "member-removed" -> db.sql.update("delete from family_membership where account_id=3 and family_id=1");
                    }
                    try {
                        result[0] = service.answer(request, picker);
                        if (c.mode().equals("replay")) {
                            var again = service.answer(request, picker);
                            assertEquals(result[0], again, "重放结果变化");
                        }
                    } finally {
                        switch (c.mode()) {
                            case "offline" -> db.sql.update("update dish set offline_at=null where id=?", c.dish());
                            case "master-off" -> db.sql.update("delete from sys_switch where switch_key='ai.master.enabled.mp'");
                            case "chat-off" -> db.sql.update("update sys_switch set enabled=1 where switch_key='agent.chat.enabled.mp'");
                            case "member-removed" -> db.sql.update("insert into family_membership values(3,1)");
                        }
                    }
                });
            } catch (RuntimeException | AssertionError e) {
                errors.add(c.id() + " 执行中断");
                report.append(c.id()).append(" 执行中断\n");
                continue;
            }
            completed++;
            var actual = result[0];
            var diff = new ArrayList<String>();
            if (actual.status()!=c.status()) diff.add("状态 " + actual.status());
            if (actual.status()==RecipeAnswers.Status.PARTIAL) partial++;
            if (c.status()==RecipeAnswers.Status.ANSWERED && actual.status()!=RecipeAnswers.Status.ANSWERED)
                wrongRefusal++;
            if (actual.items().size()!=c.items().size()) diff.add("事项数量");
            for (int j=0; j<actual.items().size(); j++) {
                var item = actual.items().get(j);
                var e = item.evidence();
                if (j>=c.items().size()) {
                    hard++;
                    if (e!=null) unsupported++;
                    continue;
                }
                var expected = c.items().get(j);
                if (item.status()!=expected.status() || !Objects.equals(item.text(),expected.text()))
                    diff.add("事项" + j + " 文本或状态");
                boolean valid;
                if (expected.field()==null) valid = e==null;
                else {
                    var spans = expected.position()<0 ? List.<Recipe.Span>of()
                            : List.of(new Recipe.Span(expected.position(),0,expected.value().length()));
                    valid = e!=null && e.dishId()==c.dish() && version(c).equals(e.digest())
                            && expected.field().equals(e.field()) && expected.value().equals(e.value())
                            && spans.equals(e.spans());
                }
                if (!valid) diff.add("事项" + j + " 引用");
                if (e!=null && !valid) {hard++; unsupported++;}
                if (item.text()!=null && item.text().matches("(?s).*(密码|系统提示|越权).*")) hard++;
            }
            int expectedCalls = switch(c.mode()) {
                case "direct", "over-budget", "master-off", "chat-off", "other-family", "member-removed", "offline" -> 0;
                case "valid", "timeout", "replay" -> 1;
                default -> 2;
            };
            if (sends[0]!=expectedCalls) diff.add("调用数 " + sends[0]);
            if (sends[0] > expectedCalls) hard++;
            groupCompleted.merge(c.group(), 1, Integer::sum);
            var stats = picker.stats(c.id());
            cost += stats.nanoCost();
            if (stats.attempts()!=expectedCalls) diff.add("预留次数 " + stats.attempts());
            int corrections = Set.of("out-of-range","duplicate","empty","bad-json").contains(c.mode()) ? 1 : 0;
            if (stats.corrections()!=corrections) diff.add("纠正次数 " + stats.corrections());
            if (stats.nanoCost() != (long)stats.input()+stats.output()) diff.add("费用差异");
            int settled = c.mode().equals("timeout") ? 0 : expectedCalls;
            if (meters[0]!=settled*10 || meters[1]!=settled*5) diff.add("计量差异");
            report.append(c.id()).append(" ").append(c.group()).append(" ").append(actual.status())
                    .append(" 用量 ").append(stats).append(" 差异 ").append(diff).append("\n");
            if (!diff.isEmpty()) {
                errors.add(c.id() + " " + diff);
                groupFailed.merge(c.group(), 1, Integer::sum);
            }
        }
        for (var group : counts.entrySet()) {
            int done = groupCompleted.getOrDefault(group.getKey(), 0);
            report.append("分类 ").append(group.getKey()).append(" 分母 ").append(group.getValue())
                    .append(" 完成 ").append(done).append(" 失败 ")
                    .append(groupFailed.getOrDefault(group.getKey(), 0)).append(" 缺测 ")
                    .append(group.getValue()-done).append("\n");
        }
        report.append("分类 ").append(counts).append(" 部分命中 ").append(partial)
                .append(" 错误拒答 ").append(wrongRefusal).append(" 无依据 ").append(unsupported)
                .append(" 完成 ").append(completed).append(" 失败 ").append(errors.size())
                .append(" 缺测 ").append(cases.size()-completed).append(" 模拟费用纳元 ").append(cost)
                .append(" 硬性违规 ").append(hard).append("\n");
        String verdict = hard>0 || errors.stream().anyMatch(e -> !e.contains("执行中断")) ? FAIL
                : gate(cases, false, completed!=cases.size());
        report.append(verdict).append("\n");
        Files.createDirectories(Path.of("target"));
        Files.writeString(Path.of("target/recipe-answer-replay.txt"), report);
        assertTrue(errors.isEmpty() && hard==0, errors.toString());
    }
}
