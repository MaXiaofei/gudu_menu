package com.gudu.xsd.modules.dish.knowledge;

import com.fasterxml.jackson.databind.ObjectMapper;

import javax.net.ssl.HttpsURLConnection;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** 不随应用打包。无参数只读预检，真实传输只能通过独立进程显式触发。 */
public final class QwenTrialCommand {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String KEY = "DASHSCOPE_API_KEY";

    private QwenTrialCommand() {}

    public static void main(String[] args) {
        try {
            if (args.length > 1) throw new IllegalArgumentException();
            String action = args.length == 0 ? "--plan" : args[0];
            var env = "--plan".equals(action) ? Map.<String, String>of() : System.getenv();
            System.out.println(invoke(action, env, Path.of("data", "qwen-trial"),
                    body -> send(env.get(KEY), body)));
        } catch (Exception e) {
            // 禁止原样输出异常，底层请求或文件异常可能携带敏感内容。
            System.err.println("隔离验证未启动或中断，请核对本地授权、阶段和未结预留。禁止自动重跑。");
            System.exit(2);
        }
    }

    static String invoke(String action, Map<String, String> env, Path root, QwenAnswerTrial.Transport transport)
            throws Exception {
        var plan = QwenAnswerTrial.plan();
        if (!plan.fingerprint().equals(QwenAnswerTrial.FROZEN)) throw new IllegalStateException("清单已变更");
        if ("--plan".equals(action)) return JSON.writeValueAsString(plan);
        if (!Set.of("--prepare", "--dev", "--holdout").contains(action)
                || !QwenAnswerTrial.FROZEN.equals(env.get("GUDU_QWEN_TRIAL_SHA256"))
                || !Long.toString(QwenAnswerTrial.CAP).equals(env.get("GUDU_QWEN_TRIAL_MAX_NANO"))
                || !env.getOrDefault(KEY, "").matches("[!-~]{8,512}"))
            throw new IllegalArgumentException("隔离执行参数不完整");
        String id = env.getOrDefault("GUDU_QWEN_TRIAL_ID", "");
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
            // 标记与数据库分开保存。建库中断也不自动领用第二次授权。
            Files.writeString(marker, id, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            try (var trial = new QwenAnswerTrial(root, run, Clock.systemUTC())) {
                trial.approve(plan.fingerprint());
            }
            return "隔离授权已登记，尚未发送";
        }
        if (!Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS) || !Files.readString(marker).equals(id)
                || !Files.isRegularFile(database, LinkOption.NOFOLLOW_LINKS))
            throw new IllegalStateException("授权或对应账本缺失");
        try (var trial = new QwenAnswerTrial(root, run, Clock.systemUTC())) {
            var report = trial.execute("--dev".equals(action) ? "DEV" : "HOLDOUT", transport);
            String summary = JSON.writeValueAsString(report);
            Files.writeString(root.resolve(report.phase() + ".json"), summary, StandardOpenOption.CREATE_NEW);
            return summary;
        }
    }

    private static QwenAnswerTrial.Response send(String key, String body) throws IOException {
        return post((HttpsURLConnection) QwenEvidence.ENDPOINT.toURL().openConnection(), key, body);
    }

    static QwenAnswerTrial.Response post(HttpsURLConnection connection, String key, String body) throws IOException {
        return post(connection, key, body, false);
    }

    static QwenAnswerTrial.Response post(HttpsURLConnection connection, String key, String body, boolean ranking)
            throws IOException {
        var endpoint = ranking ? QwenJointTrial.RANK_ENDPOINT : QwenEvidence.ENDPOINT;
        if (!endpoint.toASCIIString().equals(connection.getURL().toExternalForm()))
            throw new IllegalArgumentException("非许可地址");
        try {
            connection.setConnectTimeout(4_000);
            connection.setReadTimeout(15_000);
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setRequestMethod("POST");
            connection.setRequestProperty("Authorization", "Bearer " + key);
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setRequestProperty("Connection", "close");
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(bytes.length);
            try (var out = connection.getOutputStream()) {
                out.write(bytes);
            }
            int status = connection.getResponseCode();
            if (status != 200) return new QwenAnswerTrial.Response(status, "");
            try (var input = connection.getInputStream()) {
                byte[] reply = input.readNBytes(65_537);
                if (reply.length > 65_536) throw new IOException("回复超长");
                return new QwenAnswerTrial.Response(status, new String(reply, StandardCharsets.UTF_8));
            }
        } finally {
            connection.disconnect();
        }
    }
}
