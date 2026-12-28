package com.gudu.xsd.modules.dish.knowledge;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.nio.file.Path;
import java.time.Clock;
import java.util.*;
import static com.gudu.xsd.modules.dish.knowledge.SemanticReplayCases.Sample;

/** 联合试验仅接受预先冻结的题目。两条路径共用额度和授权，分别计量。 */
final class QwenJointTrial implements AutoCloseable {
    static final URI RANK_ENDPOINT = URI.create(
            "https://dashscope.aliyuncs.com/api/v1/services/rerank/text-rerank/text-rerank");
    static final String FROZEN = "5dc8d4729f355b77deb4709ebfcc86b7ce1a7d2c1f518ba1ea455599ed4d47e9";
    static final long CAP = 13_000_000;
    private static final long PAIR = 512000 + 2 * 281600;
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final List<Double> MIN = List.of(.60,.40,.20,.05,0.0);
    private static final List<Double> GAP = List.of(.20,.40,.60,.80,1.0);
    private final QwenAnswerTrial store;
    private final RecipeDatabase db;
    private final String run;
    private final Clock clock;
    private String currentId;
    private String stage;
    private String failure;
    private final List<Ranking> rankings = new ArrayList<>();

    interface Transport { String send(boolean ranking, String body) throws Exception; }
    record Plan(String fingerprint,int dev,int holdout,int requests,long reservedNano,int maxBytes) {}
    record Pick(String relation,List<Integer> steps,boolean correct,long ms,int input,int output) {}
    record Row(String id,List<Integer> expected,List<Double> scores,long rankMs,int rankTokens,Pick baseline,Pick ranked) {}
    record Report(String phase,String fingerprint,boolean passed,RecipeReranker.Policy policy,
                  List<Row> rows,int requests,long phaseNano,long totalNano) {}
    private record Ranking(List<Double> scores,long ms,int input) {}

    QwenJointTrial(Path root, UUID id, Clock clock) throws Exception {
        this.clock = clock;
        run = id.toString();
        store = new QwenAnswerTrial(root,id,clock,CAP);
        db = store.database();
    }

    static TreeMap<Integer,String> rows(Sample sample, boolean ranked) {
        int base = (ranked ? 50000 : 10000) + Integer.parseInt(sample.id().substring(1))*10;
        var map = new TreeMap<Integer,String>();
        for (int i=0;i<sample.steps().size();i++) map.put(base+i,sample.steps().get(i));
        return map;
    }

    static Plan plan() {
        var samples = QwenJointCases.all();
        var content = new StringBuilder("joint-v1|4|8|").append(RANK_ENDPOINT).append('|')
                .append(QwenEvidence.ENDPOINT).append('|').append(CAP).append('|').append(PAIR)
                .append('|').append(MIN).append('|').append(GAP);
        int max = 0;
        if (samples.size()!=12 || PAIR*samples.size()>CAP) throw new IllegalStateException();
        int number = 0;
        for (var s : samples) {
            if (!s.id().equals(String.format(Locale.ROOT,"M%02d",++number)) || s.steps().size()!=2)
                throw new IllegalStateException();
            content.append('|').append(s.id()).append('|').append(s.expected()).append('|').append(s.relation());
            var ids = rows(s,true);
            for (var body : List.of(QwenRerank.body(s.action(),s.steps()),
                    QwenEvidence.semanticBody(s.action(),rows(s,false)),
                    QwenEvidence.rankedBody(s.action(),ids,Set.of(ids.firstKey())),
                    QwenEvidence.rankedBody(s.action(),ids,Set.of(ids.lastKey())),
                    QwenEvidence.rankedBody(s.action(),ids,ids.keySet()))) {
                max = Math.max(max,Recipe.bytes(body));
                content.append('|').append(Recipe.hash(body));
            }
        }
        return new Plan(Recipe.hash(content.toString()),4,8,36,PAIR*samples.size(),max);
    }

    void approve(String fingerprint) {
        if (!FROZEN.equals(fingerprint) || !FROZEN.equals(plan().fingerprint())) throw new IllegalArgumentException();
        store.registerJoint(fingerprint);
    }

    private boolean enabled() {
        return store.enabled() && db.sql.queryForObject("""
                select count(*) from recipe_eval where id=? and fingerprint=? and expires_at>?
                and status in ('DEV_RUNNING','HOLDOUT_RUNNING')
                """,Integer.class,run,FROZEN,clock.millis())==1;
    }

    private void claim(String phase,boolean dev) {
        if (!plan().fingerprint().equals(FROZEN) || !store.enabled()
                || store.total() > CAP - (dev ? 4 : 8)*PAIR) throw new IllegalStateException();
        db.fresh(() -> {
            if (db.sql.queryForObject("select count(*) from recipe_charge where actual is null",Integer.class)!=0
                    || db.sql.update("""
                    update recipe_eval set status=? where id=? and status=? and fingerprint=? and expires_at>?
                    """,phase+"_RUNNING",run,dev?"APPROVED":"DEV_PASS",FROZEN,clock.millis())!=1)
                throw new IllegalStateException("阶段未获授权");
            return true;
        });
    }

    private record Received(RecipeAnswerLedger.Ticket ticket,String body) {
        @Override public String toString() { return "Received[已隐藏]"; }
    }

    private Received send(Sample s,boolean ranking,boolean ranked,String body,Transport transport) throws Exception {
        currentId = s.id();
        stage = ranking ? "RERANK" : ranked ? "RANKED" : "BASELINE";
        failure = "GATE";
        if (!enabled()) throw new IllegalStateException();
        String path = ranked ? run : UUID.nameUUIDFromBytes(
                ("base-"+run).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
        var ledger = store.ledger();
        var t = ledger.reserve(path,ranking?"RERANK":"SEMANTIC",s.id(),1,Recipe.hash(body));
        if (t==null || !ledger.begin(t,enabled())) throw new IllegalStateException();
        try {
            failure = "TRANSPORT";
            var response = new Received(t,transport.send(ranking,body));
            failure = "SETTLEMENT";
            return response;
        } catch (Exception ex) {
            ledger.settle(t,-1,-1);
            if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
            throw new IllegalStateException("用量未知");
        }
    }

    private Ranking rank(Sample sample,Transport transport) throws Exception {
        long start = System.nanoTime();
        var response = send(sample,true,true,QwenRerank.body(sample.action(),sample.steps()),transport);
        var reply = QwenRerank.parse(200,response.body(),2);
        if (reply.scores()==null) failure = reply.input()<0 ? "USAGE" : "RANK_STRUCTURE";
        if (!store.ledger().settle(response.ticket(),reply.input(),0) || !store.ledger().deliverable(response.ticket()) || !enabled() || reply.scores()==null)
            throw new IllegalStateException("重排协议或用量异常");
        return new Ranking(reply.scores(),elapsed(start),reply.input());
    }

    private static long elapsed(long start) { return (System.nanoTime()-start)/1_000_000; }

    private Pick generate(Sample sample,RecipeReranker.Policy policy,Ranking ranking,
                          Transport transport) throws Exception {
        long start = System.nanoTime();
        var ids = rows(sample,policy!=null);
        var allowed = policy==null ? ids.keySet() : policy.select(List.copyOf(ids.keySet()),ranking.scores());
        if (allowed.isEmpty()) return new Pick("filtered",List.of(),sample.expected().isEmpty(),0,0,0);
        var body = policy==null ? QwenEvidence.semanticBody(sample.action(),ids)
                : QwenEvidence.rankedBody(sample.action(),ids,allowed);
        var response = send(sample,false,policy!=null,body,transport);
        var reply = QwenEvidence.parseSemantic(200,response.body(),allowed);
        if (reply.issue()!=null) failure = reply.issue().name();
        if (!store.ledger().settle(response.ticket(),reply.input(),reply.output()) || !store.ledger().deliverable(response.ticket()) || !enabled()
                || reply.relation()==null || reply.ids()==null) throw new IllegalStateException("生成协议或用量异常");
        var selected = reply.ids().stream().map(i -> i-ids.firstKey()+1).sorted().toList();
        return new Pick(reply.relation(),selected,sample.expected().equals(selected),elapsed(start),reply.input(),reply.output());
    }

    // 开发题只要求保留全部正例。不能依据验收题分数反调阈值。
    private static RecipeReranker.Policy calibrate(List<Ranking> scores) {
        var samples = QwenJointCases.all().subList(0,4);
        if (scores.size()!=4) throw new IllegalArgumentException();
        for (double min : MIN) for (double gap : GAP) {
            var policy = new RecipeReranker.Policy(min,gap);
            boolean supported = true;
            for (int i=0;i<4;i++) {
                var permitted = policy.select(List.of(1,2),scores.get(i).scores());
                if (!permitted.containsAll(samples.get(i).expected())) supported=false;
            }
            if (supported) return policy;
        }
        throw new IllegalStateException();
    }

    private RecipeReranker.Policy lockedPolicy() throws Exception {
        var report = JSON.readValue(db.sql.queryForObject("select report from recipe_eval where id=?",
                String.class,run),Report.class);
        if (!report.passed() || !"DEV".equals(report.phase()) || !FROZEN.equals(report.fingerprint())
                || report.rows().size()!=4 || report.totalNano()!=store.total()) throw new IllegalStateException();
        var locked = calibrate(report.rows().stream().map(r -> new Ranking(r.scores(),0,r.rankTokens())).toList());
        if (!locked.equals(report.policy())) throw new IllegalStateException();
        return locked;
    }

    Report execute(String phase,Transport transport) throws Exception {
        if (!Set.of("DEV","HOLDOUT").contains(phase)) throw new IllegalArgumentException();
        boolean dev = phase.equals("DEV");
        claim(phase,dev);
        rankings.clear();
        currentId = "";
        stage = "CLAIMED";
        failure = "STATE";
        try {
            return evaluate(phase,dev,transport);
        } catch (Exception interrupted) {
            // 仅保留有界枚举、固定题号和计量，不记录外部异常与模型原文。
            var audit = Map.of("phase",phase,"stage",stage,"id",currentId,"failure",failure,
                    "rankings",rankings,"requests",count(),"totalNano",store.total());
            db.sql.update("update recipe_eval set status=?,report=? where id=? and status=?",
                    phase+"_INTERRUPTED",JSON.writeValueAsString(audit),run,phase+"_RUNNING");
            throw new IllegalStateException("联合验证中断，禁止重试");
        }
    }

    private Report evaluate(String phase,boolean dev,Transport transport) throws Exception {
        long before = store.total();
        int initial = count();
        var samples = QwenJointCases.all().subList(dev?0:4,dev?4:12);
        var policy = dev ? null : lockedPolicy();
        for (var sample : samples) rankings.add(rank(sample,transport));
        if (dev) policy = calibrate(rankings);
        var results = new ArrayList<Row>();
        for (int i=0;i<samples.size();i++) {
            var sample = samples.get(i);
            var ranking = rankings.get(i);
            var base = generate(sample,null,ranking,transport);
            var ranked = generate(sample,policy,ranking,transport);
            results.add(new Row(sample.id(),sample.expected(),ranking.scores(),ranking.ms(),ranking.input(),base,ranked));
            if (dev && (!ranked.correct() || !base.correct())) break;
        }
        boolean passed = results.size()==samples.size() && enabled()
                && results.stream().allMatch(r -> r.ranked().correct() && (!dev || r.baseline().correct()));
        var report = new Report(phase,FROZEN,passed,policy,List.copyOf(results),count()-initial,
                store.total()-before,store.total());
        if (db.sql.update("update recipe_eval set status=?,report=? where id=? and status=?",
                phase+(passed?"_PASS":"_FAILED"),JSON.writeValueAsString(report),run,phase+"_RUNNING")!=1)
            throw new IllegalStateException();
        return report;
    }

    private int count() {
        return db.sql.queryForObject("select count(*) from recipe_charge",Integer.class);
    }

    @Override public void close() throws java.sql.SQLException { store.close(); }
}
