package com.gudu.xsd.modules.dish.knowledge;

import com.fasterxml.jackson.databind.ObjectMapper;
import javax.net.ssl.HttpsURLConnection;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** 联合验证仅在单独进程中显式执行；默认入口只输出无密钥预检。 */
public final class QwenJointCommand {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String KEY = "DASHSCOPE_API_KEY";

    private QwenJointCommand() {}

    public static void main(String[] args) {
        try {
            if (args.length > 1) throw new IllegalArgumentException();
            String action = args.length == 0 ? "--plan" : args[0];
            var env = "--plan".equals(action) ? Map.<String, String>of() : System.getenv();
            System.out.println(invoke(action, env, Path.of("data", "qwen-joint"),
                    (ranking, body) -> send(env.get(KEY), body, ranking)));
        } catch (Exception e) {
            System.err.println("联合验证未启动或中断，请核对本地授权、阶段和未结预留。禁止自动重跑。");
            System.exit(2);
        }
    }

    static String invoke(String action, Map<String, String> env, Path root, QwenJointTrial.Transport transport)
            throws Exception {
        var plan = QwenJointTrial.plan();
        if ("--plan".equals(action)) return JSON.writeValueAsString(plan);
        if (!Set.of("--prepare", "--dev", "--holdout").contains(action)
                || !plan.fingerprint().equals(QwenJointTrial.FROZEN)
                || !QwenJointTrial.FROZEN.equals(env.get("GUDU_JOINT_SHA256"))
                || !Long.toString(QwenJointTrial.CAP).equals(env.get("GUDU_JOINT_MAX_NANO"))
                || !env.getOrDefault(KEY, "").matches("[!-~]{8,512}"))
            throw new IllegalArgumentException("联合验证参数不完整");
        String id = env.getOrDefault("GUDU_JOINT_ID", "");
        UUID run = UUID.fromString(id);
        if (!run.toString().equals(id)) throw new IllegalArgumentException("授权编号不合法");
        Path marker = root.resolve("approval");
        Path database = root.resolve("trials.mv.db");
        if (Files.isSymbolicLink(root) || Files.isSymbolicLink(root.getParent())
                || !Files.notExists(root.resolve("STOP"), LinkOption.NOFOLLOW_LINKS))
            throw new IllegalStateException("本地已暂停");
        if ("--prepare".equals(action)) {
            Files.createDirectories(root);
            if (!Files.notExists(database, LinkOption.NOFOLLOW_LINKS)
                    || !Files.notExists(marker, LinkOption.NOFOLLOW_LINKS))
                throw new IllegalStateException("授权已登记");
            Files.writeString(marker, id, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            try (var trial = new QwenJointTrial(root, run, Clock.systemUTC())) {
                trial.approve(plan.fingerprint());
            }
            return "联合授权已登记，尚未发送";
        }
        if (!Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS) || !Files.readString(marker).equals(id)
                || !Files.isRegularFile(database, LinkOption.NOFOLLOW_LINKS))
            throw new IllegalStateException("授权或对应账本缺失");
        try (var trial = new QwenJointTrial(root, run, Clock.systemUTC())) {
            var report = trial.execute("--dev".equals(action) ? "DEV" : "HOLDOUT", transport);
            String summary = JSON.writeValueAsString(report);
            Files.writeString(root.resolve(report.phase() + ".json"), summary, StandardOpenOption.CREATE_NEW);
            return summary;
        }
    }

    private static String send(String key, String body, boolean ranking) throws IOException {
        HttpsURLConnection connection = (HttpsURLConnection) (ranking
                ? QwenJointTrial.RANK_ENDPOINT : QwenEvidence.ENDPOINT).toURL().openConnection();
        var response = QwenTrialCommand.post(connection, key, body, ranking);
        if (response.status() != 200) {
            System.err.println((ranking ? "重排" : "生成") + "服务返回状态码 " + response.status());
            throw new IOException("模型服务状态异常");
        }
        return response.content();
    }
}
