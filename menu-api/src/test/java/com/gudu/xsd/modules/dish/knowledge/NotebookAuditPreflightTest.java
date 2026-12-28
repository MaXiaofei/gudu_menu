package com.gudu.xsd.modules.dish.knowledge;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.assertj.core.api.Assertions.*;
import static com.gudu.xsd.modules.dish.knowledge.NotebookAuditTrial.*;

class NotebookAuditPreflightTest {
    @TempDir Path temp;
    @BeforeEach void realPath() throws Exception { temp = temp.toRealPath(); }
    @Test void oneUseAndThreeReceipts() throws Exception {
        var root = temp.resolve("fresh");
        var count = new AtomicInteger();
        var samples = List.of("番茄:1个","胡萝卜:1根","土豆:1个");
        RouteModel.Transport fake = body -> {
            int i = count.getAndIncrement();
            assertThat(body).isEqualTo(LegacyNotebookProtocol.INSTANCE.body(CASES.get(i).input()));
            String item = samples.get(i);
            return new RouteModel.Response(200,NotebookGenerationTest.response(item)
                    .replace("黄瓜",item.split(":")[0]));
        };
        run(root,"fake",fake);
        assertThatThrownBy(() -> run(root,"fake",fake)).isInstanceOf(FileAlreadyExistsException.class);
        assertThat(count.get()).isEqualTo(3);
        for (var sample:CASES)
            assertThat(Files.readString(root.resolve(sample.name()).resolve("report.txt"))).contains("spent=403000","reserved=0");
    }

    @Test void verificationBatchUsesOnlyFrozenInputs() throws Exception {
        var root = temp.resolve("verify");
        var count = new AtomicInteger();
        var pairs = List.of(List.of("大白菜","食盐"),List.of("西蓝花","胡萝卜"),List.of("番茄","白糖"));
        RouteModel.Transport fake = body -> {
            int i = count.getAndIncrement();
            var pair = pairs.get(i);
            assertThat(body).contains("清水",pair.get(0),pair.get(1))
                    .isEqualTo(LegacyNotebookProtocol.INSTANCE.body(NotebookVerifyTrial.INPUTS.get(i).input()));
            return new RouteModel.Response(200,NotebookGenerationTest.response("黄瓜:1克")
                    .replace("黄瓜",pair.get(0)).replace("食盐",pair.get(1)));
        };
        NotebookVerifyTrial.verify(root,"fake",fake);
        assertThatThrownBy(() -> NotebookVerifyTrial.verify(root,"fake",fake))
                .isInstanceOf(FileAlreadyExistsException.class);
        assertThat(count.get()).isEqualTo(3);
        for (String id : List.of("V01","V02","V03"))
            assertThat(Files.readString(root.resolve(id).resolve("report.txt")))
                    .contains("notebook-verify-38-03-"+id,"reserved=0","blocked=0");
    }

    @Test void diagnosticFailureStopsWithoutBodyOrSecrets() throws Exception {
        String valid = NotebookGenerationTest.response("黄瓜:1个").replace("黄瓜","番茄").replace("食盐","白糖");
        var failures = Map.of(
                "TRANSPORT",new RouteModel.Response(503,"private-response"),
                "ENVELOPE_JSON",new RouteModel.Response(200,"private-response"),
                "UNSELECTED",new RouteModel.Response(200,valid.replace("番茄:","private-response:")),
                "AMOUNT",new RouteModel.Response(200,valid.replace("1个","0个")),
                "STEP_COUNT",new RouteModel.Response(200,valid.replace("番茄洗净切片\\\",\\\"","")),
                "UNDECLARED_IN_STEP",new RouteModel.Response(200,valid.replace("加入白糖","加入油和白糖")),
                "EXTRA_INGREDIENT",new RouteModel.Response(200,valid.replace("加入白糖","加入蜂蜜和白糖")));
        for (var entry : failures.entrySet()) {
            var root = temp.resolve(entry.getKey());
            var calls = new AtomicInteger();
            assertThatThrownBy(() -> NotebookDiagnosticTrial.verify(root,"private-key",body -> {
                calls.incrementAndGet();
                return entry.getValue();
            })).as(entry.getKey()).isInstanceOf(NotebookGeneration.Rejection.class).hasNoCause();
            assertThat(calls.get()).isOne();
            assertThat(root.resolve("D02")).doesNotExist();
            var folder = root.resolve("D01");
            assertThat(folder.resolve("result.json")).doesNotExist();
            assertThat(Files.readString(folder.resolve("reason.txt"))).isEqualTo(entry.getKey());
            boolean unknown = Set.of("TRANSPORT","ENVELOPE_JSON").contains(entry.getKey());
            assertThat(Files.readString(folder.resolve("report.txt"))).doesNotContain("private-key","private-response")
                    .contains(unknown ? "reserved=5350400" : "spent=403000, reserved=0");
        }
    }

    @Test void continuationMustUseExactFrozenSuffix() throws Exception {
        var inputs = NotebookSlicesTrial.INPUTS;
        assertThat(inputs).containsExactlyElementsOf(NotebookStabilityTrial.INPUTS.subList(9,20));
        assertThat(NotebookSlicesTrial.LIMIT).isEqualTo(11L*5350400);
        var root = temp.resolve("suffix");
        assertThatThrownBy(() -> execute(root,"fake",null,NotebookSlicesTrial.BATCH,
                NotebookStabilityTrial.INPUTS.subList(0,11))).hasMessage("CAP");
        assertThat(root).doesNotExist();
        var calls = new AtomicInteger();
        assertThatThrownBy(() -> NotebookSlicesTrial.verify(root,"fake",body -> {
            assertThat(body).isEqualTo(LegacyNotebookProtocol.INSTANCE.body(inputs.get(calls.get()).input()));
            if (calls.incrementAndGet()==1) return new RouteModel.Response(200,
                    NotebookGenerationTest.response("黄瓜:1克").replace("黄瓜","鸡胸肉"));
            return new RouteModel.Response(503,null);
        })).hasMessage("UNKNOWN_USAGE");
        assertThat(calls.get()).isEqualTo(2);
        assertThat(root.resolve("S10/result.json")).exists();
        assertThat(root.resolve("S12")).doesNotExist();
        assertThat(Files.readString(root.resolve("S11/report.txt"))).contains("reserved=5350400");
        assertThatThrownBy(() -> NotebookSlicesTrial.verify(root,"fake",body -> { throw new AssertionError(); }))
                .isInstanceOf(FileAlreadyExistsException.class);
    }

    @Test void twentyIsolatedLedgersAndNoReuse() throws Exception {
        var root = temp.resolve("twenty");
        var calls = new AtomicInteger();
        var inputs = NotebookStabilityTrial.INPUTS;
        assertThat(inputs).hasSize(20);
        for (String method : List.of("炒","蒸","煮","凉拌"))
            assertThat(inputs.stream().filter(s -> method.equals(s.input().method())).count()).isEqualTo(5);
        RouteModel.Transport fake = body -> {
            int i = calls.getAndIncrement();
            var sample = inputs.get(i);
            assertThat(sample.name()).isEqualTo("S%02d".formatted(i+1));
            assertThat(body).isEqualTo(LegacyNotebookProtocol.INSTANCE.body(sample.input()));
            var foods = sample.input().foods();
            String first = foods.get(0);
            String last = foods.get(foods.size()-1);
            String reply = NotebookGenerationTest.response("黄瓜:1克")
                    .replace("黄瓜",first.replace("(瘦)","").replace("(北)",""))
                    .replace(first.split("[(]")[0]+":1克",first+":1克")
                    .replace("食盐",last);
            return new RouteModel.Response(200,reply);
        };
        NotebookStabilityTrial.verify(root,"fake",fake);
        assertThatThrownBy(() -> NotebookStabilityTrial.verify(root,"fake",fake))
                .isInstanceOf(FileAlreadyExistsException.class);
        assertThat(calls.get()).isEqualTo(20);
        assertThat(Files.readString(root.resolve("claimed"))).isEqualTo("notebook-stability-38-05 107008000");
        for (var sample : inputs)
            assertThat(Files.readString(root.resolve(sample.name()).resolve("report.txt")))
                    .contains("spent=403000, reserved=0, blocked=0");
    }

    @Test void expandedBatchStopsAfterFirstProtocolError() throws Exception {
        var root = temp.resolve("short");
        var calls = new AtomicInteger();
        assertThatThrownBy(() -> NotebookStabilityTrial.verify(root,"fake",body -> {
            if (calls.incrementAndGet()==1) return new RouteModel.Response(200,
                    NotebookGenerationTest.response("黄瓜:1个").replace("黄瓜","番茄").replace("食盐","白糖"));
            return new RouteModel.Response(200,NotebookGenerationTest.response("花生:1克"));
        })).hasMessage("INVALID_OR_REVOKED_RESULT");
        assertThat(calls.get()).isEqualTo(2);
        assertThat(root.resolve("S03")).doesNotExist();
        assertThat(Files.readString(root.resolve("S02/reason.txt"))).isEqualTo("UNSELECTED");
    }

    @Test void stopAndCapBeforeTransmission() throws Exception {
        assertThatThrownBy(() -> check(temp,5350399L)).hasMessage("CAP");
        Files.createFile(temp.resolve("STOP"));
        assertThatThrownBy(() -> run(temp.resolve("denied"),"fake",body -> {throw new AssertionError();})).hasMessage("STOP");
    }

    @Test void firstBadResponseMustEndRun() throws Exception {
        for (int status : List.of(200,503)) {
            var root = temp.resolve("error"+status);
            var count = new AtomicInteger();
            assertThatThrownBy(() -> run(root,"fake",body -> {
                count.incrementAndGet();
                return new RouteModel.Response(status,NotebookGenerationTest.response("花生:2克"));
            })).hasMessage(status==200 ? "INVALID_OR_REVOKED_RESULT" : "UNKNOWN_USAGE");
            assertThat(count.get()).isOne();
            assertThat(root.resolve("A02")).doesNotExist();
            assertThat(Files.readString(root.resolve("A01/report.txt")))
                    .contains(status==200 ? "spent=403000" : "reserved=5350400");
        }
    }
}
