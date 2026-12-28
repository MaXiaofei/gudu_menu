package com.gudu.xsd.modules.dish.knowledge;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Clock;
import java.util.*;
import javax.net.ssl.HttpsURLConnection;

/** 独立测试进程，只能比较冻结的指令，不支持自定义问题或地址。 */
public final class QwenPromptComparison {
    static final String FROZEN = "0ecdbea008636f81d0a38366c3fdafc2d4346ee2deb9c68633fbd418d1125ff7";
    private static final long CAP = 24L * 281600;
    static final long HOLDOUT_CAP = 8L * 281600;
    static final String HOLDOUT_HASH = "dd657b82f0decc5c15f9d6d87f58c44b2499180d40a12e21540c47da94e5e27d";
    static final long OBJECT38_CAP = 31_956_300L-5_941_300L;
    static final String OBJECT38_HASH = "6d75da9ddaa45d3328c098ea098f3ee8eb2643fd4c8e606a9f46257f8d7e2df0";
    static final long ACTION38_CAP = 31_956_300L-4_405_100L;
    static final String ACTION38_HASH = "c2b358cfb7276f4dbfb69f6f06842b4d8fc255f2e9ea028e751b9bb1b56ad171";
    static final String FLASH38_HASH = "43e107efa8781a42cae43d8a9f9ea91f5b4551645e374766d7e53b161a0d58bb";
    static final String RANGE_HASH = "5d11fac9270adb34fc3feffe2619c86dc543225b48af07ed5aaebd2f7453f082";
    static final String NUMBERED_HASH = "4ca3de6eedad67037c91fa1a5bf17cbb5dfb75c85888a54c5b261a8a277a0292";
    static final String POLARITY_HASH = "e186ff29927fef6337331412e5a06c0d7132bc33111efd587f1dfb169428edcb";
    static final String LITERAL_HASH = "5da48cfb8880d3fb6ccb7938df308f45daa5e7cc152cf479dead66d19c9918c3";
    static final String OPPOSITION_HASH = "c472fcb5778e7ac048a97c46003e5e76e58bedeb933e894de00bc79938e925bc";
    static final String TIMING_HASH = "70321acf460f5eaa6d4fc063e9ae1cc6d45759c3aff04c4729f65a984ed3f58f";
    static final String VESSEL_HASH = "36cab0b7dab9c57a2710b79040dfdb00e47baa49c2898230cc98e06aba59c7f1";
    static final String CONSTRAINT_HASH = "2db1d413790d5684b6340c2098cc5e741e1781e17f8123defaf50b0581936aff";
    static final String FIXED_HASH = "7383b0d091317901aaa84b81e87cb25cd9591cf5f7031fd3c9bf2a9cb18ce818";
    static final String QUOTES_HASH = "75b93a5266b358fd662f0632a97def0cabf10e9aabe207f4b03a522fd878091c";
    static final String CONTRAST_HASH = "14a9501b3d12ff665d3b8a9db8d441be77f2097cdf3ef478a657c136e5cdf90b";
    static final String STRICT_HASH = "9d950f632c27767bf7ad2b654b2061ebf596ac74b346262df0447ac7c6c3ea1a";
    static final String ALIGNED_HASH = "9a6b16463c3ad9a564b304d7d9f77695d8ae5aee97cd43594b6e7a25dec94b97";
    static final String STEP_HASH = "b82b8e9f07ca7a26d6609b5f092b5668e0c89615269a5f507bf38480223c3e60";
    static final String SCOPE_HASH = "d76cc89bc183ba6cddb755a91c17d9fd537f3795e8bdafdeef50ebdd6d342eb1";
    static final long SCOPE_CAP = 16L * 281600;
    private static final String KEY = "DASHSCOPE_API_KEY";
    private static final ObjectMapper JSON = new ObjectMapper();

    private record Request(SemanticReplayCases.Sample sample, boolean candidate, String body) {
        @Override public String toString() { return "Request[已隐藏]"; }
    }
    private record Result(String id,String version,String issue,List<Integer> selected,boolean correct,
                          String relation,boolean relationMatched,int input,int output,long ms,long nano,
                          Map<String,Object> diagnostic,
                          @JsonInclude(JsonInclude.Include.NON_NULL) Assessment assessment,
                          @JsonInclude(JsonInclude.Include.NON_NULL) Protection protection) {
        boolean passesGate() {
            return (assessment == null ? correct : assessment.passed())
                    && (protection == null || protection.correct());
        }
    }

    private record Protection(List<Integer> selected,String reason,boolean correct,boolean missedSupport) {}

    // 只在收到响应后调用。评分依据不进入提示、候选或请求摘要。
    private record Assessment(String reason, boolean passed) {
        static Assessment of(SemanticReplayCases.Sample sample, boolean valid, List<Integer> selected,
                             boolean sameIds, boolean sameRelation) {
            if (!valid) return new Assessment("INVALID", false);
            if (!sameIds) return new Assessment(selected.isEmpty() ? "MISSED_SUPPORT" : "WRONG_CITATION", false);
            if (!sameRelation && "conflict".equals(sample.relation()))
                return new Assessment("MISSED_CONFLICT", false);
            return new Assessment(sameRelation ? "MATCH" : "RELATION_ONLY", true);
        }
    }
    private QwenPromptComparison() {}

    static long flash38Limit(String hash) {
        if (FLASH38_HASH.equals(hash)) return QwenGeneration.FLASH_38.batchCap;
        if (ACTION38_HASH.equals(hash)) return ACTION38_CAP;
        if (OBJECT38_HASH.equals(hash)) return OBJECT38_CAP;
        return 0L;
    }

    static String defaultAction() { return Variant.FLASH38.command+"-plan"; }

    public static void main(String[] args) {
        try {
            if (args.length>1) throw new IllegalArgumentException();
            String action = args.length==0 ? defaultAction() : args[0];
            var variant = Variant.from(action);
            boolean execute = "--quotes".equals(action) || "--once".equals(action) || "--holdout".equals(action)
                    || (variant != null && variant.command.equals(action));
            var env = execute ? System.getenv() : Map.<String,String>of();
            System.out.println(invoke(action,env,Path.of("data","qwen-prompt-compare"),body ->
                    QwenTrialCommand.post((HttpsURLConnection)QwenEvidence.ENDPOINT.toURL().openConnection(),
                            env.get(KEY),body)));
        } catch (Exception ex) {
            System.err.println("提示词对照未完成，请保留隔离账本，禁止重跑。");
            System.exit(2);
        }
    }

    private static List<Request> requests() throws IOException {
        if (!QwenJointTrial.FROZEN.equals(QwenJointTrial.plan().fingerprint())) throw new IllegalStateException();
        var all = QwenJointCases.all();
        var requests = new ArrayList<Request>();
        for (var group : List.of(all.subList(0,4),all.subList(4,12))) {
            for (boolean candidate : List.of(true,false)) {
                for (var sample : group) {
                    var ids = QwenJointTrial.rows(sample,false);
                    String old = QwenEvidence.semanticBody(sample.action(),ids);
                    String next = QwenSelectionCandidate.body(sample.action(),ids,null);
                    var a = JSON.readTree(old);
                    var b = JSON.readTree(next);
                    var previous = ((ObjectNode)a.at("/messages/0")).remove("content");
                    var proposed = ((ObjectNode)b.at("/messages/0")).remove("content");
                    if (previous.equals(proposed) || !a.equals(b))
                        throw new IllegalStateException("对照条件发生变化");
                    requests.add(new Request(sample,candidate,candidate?next:old));
                }
            }
        }
        return List.copyOf(requests);
    }

    static String invoke(String action,Map<String,String> env,Path root,QwenAnswerTrial.Transport transport)
            throws Exception {
        var requests = requests();
        var digest = new StringBuilder("prompt-v1|").append(QwenJointTrial.FROZEN)
                .append('|').append(QwenEvidence.ENDPOINT).append('|').append(CAP);
        int max=0;
        for (var r : requests) {
            digest.append('|').append(r.sample().id()).append('|').append(r.candidate())
                    .append('|').append(Recipe.hash(r.body()));
            max=Math.max(max,Recipe.bytes(r.body()));
        }
        String hash=Recipe.hash(digest.toString());
        if (requests.size()!=24 || max+128>1024) throw new IllegalStateException();
        var variant = Variant.from(action);
        if ("--quotes".equals(action) || "--quotes-plan".equals(action)) {
            if (!FROZEN.equals(hash)) throw new IllegalStateException("原清单已变化");
            return quotes(action,env,root,transport);
        }
        if (variant != null) {
            if (!FROZEN.equals(hash)) throw new IllegalStateException("原清单已变化");
            return scope(variant,action,env,root,transport);
        }
        boolean holdout = Set.of("--holdout-plan","--holdout").contains(action);
        long limit = holdout ? HOLDOUT_CAP : CAP;
        String prefix = holdout ? "GUDU_HOLDOUT_" : "GUDU_COMPARE_";
        if (holdout) {
            if (!FROZEN.equals(hash)) throw new IllegalStateException("旧清单已变化");
            requests = requests.subList(8,16);
            var frozen = new StringBuilder("holdout-v1|").append(hash).append('|').append(limit);
            max=0;
            for (int i=0;i<8;i++) {
                var request=requests.get(i);
                if (!request.candidate() || !request.sample().id().equals(String.format(Locale.ROOT,"M%02d",5+i)))
                    throw new IllegalStateException();
                frozen.append('|').append(Recipe.hash(request.body()));
                max=Math.max(max,Recipe.bytes(request.body()));
            }
            hash=Recipe.hash(frozen.toString());
        }
        if ("--plan".equals(action) || "--holdout-plan".equals(action))
            return JSON.writeValueAsString(Map.of("fingerprint",hash,
                    "requests",requests.size(),"nano",limit,"maxBytes",max));
        String expected = holdout ? HOLDOUT_HASH : FROZEN;
        if (!Set.of("--once","--holdout").contains(action) || !expected.equals(hash)
                || !hash.equals(env.get(prefix+"SHA256"))
                || !Long.toString(limit).equals(env.get(prefix+"MAX_NANO"))
                || !env.getOrDefault(KEY,"").matches("[!-~]{8,512}")) throw new IllegalArgumentException();
        if (holdout) {
            requireOnlyDevelopment(root);
            root=root.resolveSibling("qwen-candidate-holdout");
        }
        return run(requests,env.getOrDefault(prefix+"ID",""),root,transport,hash,limit,
                holdout ? Mode.ONE_GROUP : Mode.TWO_GROUPS);
    }

    private enum Mode { ONE_GROUP, TWO_GROUPS, STEP_LABELS, QUOTES, CONTRAST, FIXED, CONSTRAINT, TIMING, OPPOSITION;

        String failureAt(int completed) {
            if (this==OPPOSITION && completed==4) return "DIAGNOSTIC_FAILED";
            int offset=this==OPPOSITION ? 4 : 0;
            if (this!=ONE_GROUP && completed==offset+8) return "DEV_FAILED";
            if ((this==CONSTRAINT || this==OPPOSITION) && completed==offset+16) return "REGRESSION_FAILED";
            return null;
        }
    }

    private enum Variant {
        OBJECT38("--object38", "object38-v1|", "GUDU_OBJECT38_", "qwen-object38-check", OBJECT38_HASH),
        ACTION38("--action38", "action38-v1|", "GUDU_ACTION38_", "qwen-action38-check", ACTION38_HASH),
        FLASH38("--flash38", "flash38-v1|", "GUDU_FLASH38_", "qwen-flash38-check", FLASH38_HASH),
        RANGE("--range", "range-v1|", "GUDU_RANGE_", "qwen-range-check", RANGE_HASH),
        NUMBERED("--numbered", "numbered-v1|", "GUDU_NUMBERED_", "qwen-numbered-check", NUMBERED_HASH),
        POLARITY("--polarity", "polarity-v1|", "GUDU_POLARITY_", "qwen-polarity-check", POLARITY_HASH),
        LITERAL("--literal", "literal-v1|", "GUDU_LITERAL_", "qwen-literal-check", LITERAL_HASH),
        OPPOSITION("--opposition", "opposition-v1|", "GUDU_OPPOSITION_", "qwen-opposition-check", OPPOSITION_HASH),
        TIMING("--timing", "timing-v1|", "GUDU_TIMING_", "qwen-timing-check", TIMING_HASH),
        VESSEL("--vessel", "vessel-v1|", "GUDU_VESSEL_", "qwen-vessel-check", VESSEL_HASH),
        CONSTRAINT("--constraint", "constraint-v1|", "GUDU_CONSTRAINT_", "qwen-constraint-check", CONSTRAINT_HASH),
        FIXED("--fixed", "fixed-v1|", "GUDU_FIXED_", "qwen-fixed-check", FIXED_HASH),
        SCOPE("--scope", "scope-v1|", "GUDU_SCOPE_", "qwen-scope-check", SCOPE_HASH),
        STEPS("--steps", "steps-v1|", "GUDU_STEPS_", "qwen-step-check", STEP_HASH),
        ALIGNED("--aligned", "aligned-v1|", "GUDU_ALIGNED_", "qwen-aligned-check", ALIGNED_HASH),
        STRICT("--strict", "strict-v1|", "GUDU_STRICT_", "qwen-strict-check", STRICT_HASH);

        private final String command, version, prefix, directory, expected;
        Variant(String command, String version, String prefix, String directory, String expected) {
            this.command = command;
            this.version = version;
            this.prefix = prefix;
            this.directory = directory;
            this.expected = expected;
        }
        static Variant from(String action) {
            for (var variant : values())
                if (variant.command.equals(action) || (variant.command + "-plan").equals(action)) return variant;
            return null;
        }
    }

    @FunctionalInterface
    private interface BodyBuilder {
        String build(String action,SortedMap<Integer,String> rows) throws IOException;
    }
    private record Batch(List<Request> requests,String hash,int max) {}

    private static Batch batch(String version,BodyBuilder builder) throws IOException {
        return batch(version,builder,false);
    }

    private static Batch batch(String version,BodyBuilder builder,boolean independent) throws IOException {
        var samples = new ArrayList<>(QwenJointCases.all().subList(4,12));
        samples.addAll(QwenScopeCases.all());
        if (samples.size()!=16) throw new IllegalStateException("回归题数不符");
        if (independent) {
            samples.addAll(QwenConstraintCases.all());
            if (samples.size()!=24) throw new IllegalStateException("独立题数不符");
        }
        return buildBatch(version,builder,samples,independent?CAP:SCOPE_CAP,
                i -> String.format(Locale.ROOT,"M%02d",i+5));
    }

    private static Batch buildBatch(String version,BodyBuilder builder,List<SemanticReplayCases.Sample> samples,
                                    long limit,java.util.function.IntFunction<String> expectedId) throws IOException {
        var requests = new ArrayList<Request>();
        var digest = new StringBuilder(version).append(FROZEN).append('|').append(limit);
        int max = 0;
        for (var sample : samples) {
            String id=expectedId.apply(requests.size());
            if (!sample.id().equals(id) || sample.steps().size()!=2)
                throw new IllegalStateException("题序变化");
            var rows=QwenJointTrial.rows(sample,false);
            String body=builder.build(sample.action(),rows);
            digest.append('|').append(sample.id()).append('|').append(sample.relation())
                    .append('|').append(sample.expected()).append('|').append(Recipe.hash(body));
            requests.add(new Request(sample,true,body));
            max=Math.max(max,Recipe.bytes(body));
        }
        return new Batch(List.copyOf(requests),Recipe.hash(digest.toString()),max);
    }

    private static String quotes(String action,Map<String,String> env,Path original,
                                 QwenAnswerTrial.Transport transport) throws Exception {
        var first=batch("quotes-v1|",(a,r) -> QwenQuoteEvidence.body(a,r,false));
        var second=batch("contrast-v1|",(a,r) -> QwenQuoteEvidence.body(a,r,true));
        if ("--quotes-plan".equals(action))
            return JSON.writeValueAsString(Map.of("fingerprint",first.hash(),"alternate",second.hash(),
                    "requests",24,"nano",CAP,"maxBytes",Math.max(first.max(),second.max())));
        String id=env.getOrDefault("GUDU_QUOTES_ID","");
        String other=env.getOrDefault("GUDU_CONTRAST_ID","");
        if (!QUOTES_HASH.equals(first.hash()) || !CONTRAST_HASH.equals(second.hash())
                || !first.hash().equals(env.get("GUDU_QUOTES_SHA256"))
                || !second.hash().equals(env.get("GUDU_CONTRAST_SHA256"))
                || !Long.toString(CAP).equals(env.get("GUDU_QUOTES_MAX_NANO"))
                || !env.getOrDefault(KEY,"").matches("[!-~]{8,512}")
                || id.equals(other) || !UUID.fromString(id).toString().equals(id)
                || !UUID.fromString(other).toString().equals(other)) throw new IllegalArgumentException();
        Path root=original.resolveSibling("qwen-quotes-check");
        String report=run(first.requests(),id,root,transport,first.hash(),SCOPE_CAP,Mode.QUOTES);
        // 仅信任同一调用刚结算的首组，不读取可被替换的历史文件。
        var result=JSON.readTree(report);
        if (!"DEV_FAILED".equals(result.path("status").asText())) return report;
        var rows=result.path("rows");
        if (rows.size()!=8) throw new IllegalStateException();
        long cost=0;
        for (int i=0;i<8;i++) {
            var row=rows.get(i);
            if (!first.requests().get(i).sample().id().equals(row.path("id").asText())
                    || !"OK".equals(row.path("issue").asText())) throw new IllegalStateException();
            cost+=row.get("nano").longValue();
        }
        if (cost>HOLDOUT_CAP || cost!=result.get("nano").longValue()) throw new IllegalStateException();
        if (!Files.notExists(root.resolve("STOP"),LinkOption.NOFOLLOW_LINKS)) return report;
        return run(second.requests(),other,root.resolve("alternate"),transport,second.hash(),SCOPE_CAP,Mode.CONTRAST);
    }

    private static String scope(Variant variant,String action,Map<String,String> env,Path original,
                                QwenAnswerTrial.Transport transport) throws Exception {
        boolean constraints=variant==Variant.CONSTRAINT || variant==Variant.VESSEL;
        boolean timing=variant==Variant.TIMING;
        long limit=switch (variant) {
            case OBJECT38, ACTION38, FLASH38 -> flash38Limit(variant.expected);
            case RANGE -> 8_329_600L-1_557_200L;
            case NUMBERED -> 8_329_600L-1_390_400L;
            case POLARITY -> 8_329_600L-444_800L-157_600L;
            case LITERAL, OPPOSITION -> QwenOppositionEvidence.LIMIT;
            case TIMING -> QwenTimingEvidence.LIMIT;
            default -> constraints?CAP:SCOPE_CAP;
        };
        BodyBuilder builder=switch (variant) {
            case OBJECT38 -> QwenFlash38Evidence::objectBody;
            case ACTION38 -> QwenFlash38Evidence::actionBody;
            case FLASH38 -> QwenFlash38Evidence::body;
            case RANGE -> QwenNumberedEvidence::range;
            case NUMBERED -> QwenNumberedEvidence::body;
            case POLARITY -> QwenOppositionEvidence::polarity;
            case LITERAL -> QwenOppositionEvidence::literal;
            case OPPOSITION -> QwenOppositionEvidence::body;
            case TIMING -> QwenTimingEvidence::body;
            case VESSEL -> QwenVesselEvidence::body;
            case CONSTRAINT -> QwenConstraintEvidence::body;
            case FIXED -> QwenFixedEvidence::body;
            case SCOPE -> QwenScopedPrompt::body;
            case STEPS -> QwenStepPrompt::body;
            case ALIGNED -> QwenStepPrompt::aligned;
            case STRICT -> QwenStrictPrompt::body;
        };
        var plan=switch (variant) {
            case TIMING -> buildBatch(variant.version,builder,QwenTimingEvidence.samples(),limit,
                    List.of("M17","M19","T01","T02","T03","T04")::get);
            case OBJECT38, ACTION38, FLASH38, RANGE, NUMBERED, POLARITY, LITERAL, OPPOSITION -> buildBatch(variant.version,builder,QwenOppositionEvidence.samples(),limit,
                    i -> String.format(Locale.ROOT,i<4?"T%02d":"M%02d",i+1));
            default -> batch(variant.version,builder,constraints);
        };
        String hash=plan.hash();
        int max=plan.max();
        var requests=plan.requests();
        if (action.endsWith("-plan"))
            return JSON.writeValueAsString(Map.of("fingerprint",hash,"requests",requests.size(),"nano",limit,"maxBytes",max));
        String prefix=variant.prefix;
        if (!variant.expected.equals(hash) || !hash.equals(env.get(prefix+"SHA256"))
                || !Long.toString(limit).equals(env.get(prefix+"MAX_NANO"))
                || !env.getOrDefault(KEY,"").matches("[!-~]{8,512}")) throw new IllegalArgumentException();
        var root=original.resolveSibling(variant.directory);
        String id=env.getOrDefault(prefix+"ID","");
        if (timing) QwenTimingEvidence.requireSettled(original.resolveSibling(Variant.VESSEL.directory),id);
        Path prior=priorStop(root,hash);
        if (prior!=null && !Files.notExists(prior,LinkOption.NOFOLLOW_LINKS))
            throw new IllegalStateException("前批关停");
        return run(requests,id,root,transport,hash,limit,
                switch (variant) {
                    case OBJECT38, ACTION38, FLASH38, RANGE, NUMBERED, POLARITY, LITERAL, OPPOSITION -> Mode.OPPOSITION;
                    case TIMING -> Mode.TIMING;
                    case CONSTRAINT, VESSEL -> Mode.CONSTRAINT;
                    case SCOPE -> Mode.TWO_GROUPS;
                    case FIXED -> Mode.FIXED;
                    case STEPS, ALIGNED, STRICT -> Mode.STEP_LABELS;
                });
    }

    private static Path priorStop(Path root,String hash) {
        if (OBJECT38_HASH.equals(hash)) return root.resolveSibling(Variant.ACTION38.directory).resolve("STOP");
        if (ACTION38_HASH.equals(hash)) return root.resolveSibling(Variant.FLASH38.directory).resolve("STOP");
        if (FLASH38_HASH.equals(hash)) return root.resolveSibling(Variant.RANGE.directory).resolve("STOP");
        if (RANGE_HASH.equals(hash)) return root.resolveSibling(Variant.NUMBERED.directory).resolve("STOP");
        if (NUMBERED_HASH.equals(hash)) return root.resolveSibling(Variant.POLARITY.directory).resolve("STOP");
        if (POLARITY_HASH.equals(hash)) return root.resolveSibling(Variant.LITERAL.directory).resolve("STOP");
        if (LITERAL_HASH.equals(hash)) return root.resolveSibling(Variant.OPPOSITION.directory).resolve("STOP");
        return null;
    }

    private static String run(List<Request> requests,String id,Path root,QwenAnswerTrial.Transport transport,
                              String hash,long limit,Mode mode) throws Exception {
        UUID run=UUID.fromString(id);
        if (!run.toString().equals(id)) throw new IllegalArgumentException();
        if (Files.isSymbolicLink(root) || Files.isSymbolicLink(root.toAbsolutePath().getParent())
                || !Files.notExists(root.resolve("STOP"),LinkOption.NOFOLLOW_LINKS)
                || !Files.notExists(root.resolve("trials.mv.db"),LinkOption.NOFOLLOW_LINKS)
                || !Files.notExists(root.resolve("approval"),LinkOption.NOFOLLOW_LINKS))
            throw new IllegalStateException("已停用或已领取");
        Files.createDirectories(root);
        Files.writeString(root.resolve("approval"),id,StandardOpenOption.CREATE_NEW);
        Path parentStop=switch (mode) {
            case CONTRAST -> root.getParent().resolve("STOP");
            case TIMING -> root.resolveSibling(Variant.VESSEL.directory).resolve("STOP");
            case OPPOSITION -> priorStop(root,hash);
            default -> null;
        };
        var generation=flash38Limit(hash)>0
                ? QwenGeneration.FLASH_38 : QwenGeneration.FLASH_37;
        try (var store = new QwenAnswerTrial(root,run,Clock.systemUTC(),limit,parentStop,generation)) {
            store.registerComparison(hash);
            var results = new ArrayList<Result>();
            String status="INTERRUPTED";
            for (var request : requests) {
                if (!store.enabled() || store.total()>limit-generation.hold()) break;
                var row = evaluate(store,id,request,transport,mode,NUMBERED_HASH.equals(hash) || RANGE_HASH.equals(hash));
                if (row==null) break;
                results.add(row);
                boolean valid = "OK".equals(row.issue()) && store.enabled();
                boolean complete = results.size()==requests.size();
                String failure=mode.failureAt(results.size());
                boolean matched = results.stream().filter(r -> r.version().equals("candidate"))
                        .allMatch(Result::passesGate);
                boolean stop = !valid || (failure!=null && !matched) || complete;
                if (stop && valid)
                    status = matched ? "PASS" : mode==Mode.TIMING ? "DIAGNOSTIC_FAILED"
                            : failure!=null ? failure : "HOLDOUT_FAILED";
                save(store,id,hash,stop?status:"RUNNING",results);
                if (stop) break;
            }
            String report=save(store,id,hash,status,results);
            Files.writeString(root.resolve("result.json"),report,StandardOpenOption.CREATE_NEW);
            return report;
        }
    }

    private static void requireOnlyDevelopment(Path root) throws IOException {
        Path file = root.resolve("result.json");
        if (Files.isSymbolicLink(root) || !Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)
                || Files.size(file)>65536 || !Files.notExists(root.resolve("STOP"),LinkOption.NOFOLLOW_LINKS))
            throw new IllegalStateException("前置记录不可用");
        var prior = JSON.readTree(Files.readString(file));
        var results = prior.path("rows");
        if (!FROZEN.equals(prior.path("fingerprint").asText())
                || !"INTERRUPTED".equals(prior.path("status").asText())
                || !results.isArray() || results.size()!=8) throw new IllegalStateException();
        for (int i=0;i<8;i++) {
            var row=results.get(i);
            if (!QwenJointCases.all().get(i%4).id().equals(row.path("id").asText())
                    || !(i<4?"candidate":"baseline").equals(row.path("version").asText())
                    || !(i==7?"STRUCTURE":"OK").equals(row.path("issue").asText())
                    || (i<4 && !row.path("correct").asBoolean())) throw new IllegalStateException();
        }
    }

    private static String save(QwenAnswerTrial store,String id,String hash,String status,List<Result> rows) throws IOException {
        String report=JSON.writeValueAsString(Map.of("status",status,"rows",rows,
                "nano",store.total(),"fingerprint",hash));
        if (store.database().sql.update("update recipe_eval set status=?,report=? where id=? and fingerprint=?",
                status,report,id,hash)!=1) throw new IllegalStateException();
        return report;
    }

    private static Result evaluate(QwenAnswerTrial store,String run,Request r,QwenAnswerTrial.Transport transport,Mode mode,boolean numbered) {
        var sample=r.sample();
        var rows=QwenJointTrial.rows(sample,false);
        String version=r.candidate()?"candidate":"baseline";
        String path=UUID.nameUUIDFromBytes((run+version).getBytes(StandardCharsets.UTF_8)).toString();
        var ledger=store.ledger();
        long before=store.total();
        // 新八题使用现有独立验收账本的 H01 至 H08，报告仍以冻结题号列示。
        boolean independent=(mode==Mode.CONSTRAINT || mode==Mode.OPPOSITION) && sample.id().matches("M2[1-8]");
        String question=independent?"H0"+sample.id().charAt(2):sample.id();
        if ((mode==Mode.TIMING || mode==Mode.OPPOSITION) && question.startsWith("T")) question="M"+question.substring(1);
        var ticket=ledger.reserve(path,independent?"HOLDOUT":"SEMANTIC",question,1,Recipe.hash(r.body()));
        if (ticket==null || !ledger.begin(ticket,store.enabled())) return null;
        long start=System.nanoTime();
        QwenAnswerTrial.Response response=null;
        try {
            response=transport.send(r.body());
        } catch (Exception error) {
            if (error instanceof InterruptedException) Thread.currentThread().interrupt();
        }
        long elapsed=(System.nanoTime()-start)/1_000_000;
        int status=response==null?0:response.status();
        String raw=response==null?null:response.content();
        var decision=switch (mode) {
            case OPPOSITION -> store.generation()==QwenGeneration.FLASH_38
                    ? QwenFlash38Evidence.decode(status,raw,rows)
                    : numbered?QwenNumberedEvidence.decode(status,raw,rows):QwenFixedEvidence.decode(status,raw,rows);
            case FIXED, CONSTRAINT, TIMING -> QwenFixedEvidence.decode(status,raw,rows);
            case STEP_LABELS -> QwenStepLabels.decode(status,raw,rows);
            case QUOTES, CONTRAST -> QwenQuoteEvidence.decode(status,raw,rows);
            default -> null;
        };
        boolean stepwise=decision!=null;
        var parsed=stepwise?decision.reply():QwenEvidence.parseSemantic(status,raw,rows.keySet());
        boolean settled=ledger.settle(ticket,parsed.input(),parsed.output());
        boolean active=store.enabled() && ledger.deliverable(ticket);
        String issue=response==null?"TRANSPORT":status!=200?"HTTP_"+status:
                parsed.issue()!=null?parsed.issue().name():!settled?"SETTLEMENT":!active?"STOP":"OK";
        boolean valid="OK".equals(issue);
        List<Integer> selected=valid?parsed.ids().stream().map(i->i-rows.firstKey()+1).sorted().toList():List.of();
        Map<String,Object> diagnostic = Map.of();
        if (active && status == 200 && raw != null && raw.length() <= 65536) {
            if (stepwise && valid) diagnostic = Map.of("labels", decision.labels());
            else if (stepwise) diagnostic = decision.diagnostic();
            else if (!valid) diagnostic = QwenProbe.structure(raw);
        }
        boolean sameIds = valid && selected.equals(sample.expected());
        boolean sameRelation = valid && sample.relation().equals(parsed.relation());
        var assessment = stepwise ? Assessment.of(sample, valid, selected, sameIds, sameRelation) : null;
        Protection protection=null;
        var review=!valid?null:switch (mode) {
            case OPPOSITION -> QwenOppositionEvidence.protect(sample.action(),sample.steps(),selected);
            case TIMING -> QwenTimingEvidence.protect(sample.action(),sample.steps(),selected);
            case CONSTRAINT -> QwenConstraintEvidence.check(sample.action(),sample.steps(),selected);
            default -> null;
        };
        if (review!=null) {
            protection=new Protection(review.selected(),review.reason(),review.selected().equals(sample.expected()),
                    !sample.expected().isEmpty() && review.selected().isEmpty());
        }
        return new Result(sample.id(),version,issue,selected,sameIds,
                valid?parsed.relation():null,sameRelation,
                parsed.input(),parsed.output(),elapsed,store.total()-before,diagnostic,assessment,protection);
    }
}
