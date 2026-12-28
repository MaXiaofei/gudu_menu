package com.gudu.xsd.modules.agent.application.notebook;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gudu.xsd.common.tenant.TenantContextHolder;
import com.gudu.xsd.modules.family.application.FamilyQueryApi;
import com.gudu.xsd.modules.family.domain.event.*;
import com.gudu.xsd.modules.identity.application.AccountErasureStep;
import com.gudu.xsd.modules.nutrition.application.IngredientCatalogAppService;
import com.gudu.xsd.modules.preference.application.UserPreferenceAppService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.function.Function;

import static com.gudu.xsd.modules.agent.application.notebook.RecipeNotebook.Kind.*;

/** 第四期内部入口。仅枚举常量可作为表名，所有普通操作锁定当前家庭。 */
@Service
public class RecipeNotebook implements AccountErasureStep {
    public enum Kind {
        PERSONAL("recipe_personal_memory"), FAMILY("recipe_family_memory"), DRAFT("recipe_creation_draft");
        final String table;
        Kind(String table) { this.table = table; }
    }

    public record Entry(long id, long version, String category, String state, String body) {
        @Override public String toString() { return "Entry[" + id + "," + version + "]"; }
    }
    private record Actor(long family, long account, long profile, long membership, boolean owner) {}
    private record Row(Entry entry, long profile, long account, long membership) {
        boolean mine(Actor a) {
            return profile == a.profile && account == a.account && membership == a.membership;
        }
    }
    private static final RowMapper<Row> MAPPER = (rs, n) -> new Row(
            new Entry(rs.getLong("id"), rs.getLong("version"), rs.getString("category"),
                    rs.getString("state"), rs.getString("body")),
            rs.getLong("profile_id"), rs.getLong("account_id"), rs.getLong("membership_id"));
    private static final String CLEAR = " SET body=NULL,category='REMOVED',state='DELETED',version=version+1,approver_id=NULL";
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final ObjectMapper json;
    private final UserPreferenceAppService preferences;
    private final IngredientCatalogAppService catalog;
    private final FamilyQueryApi families;
    private final boolean enabled;

    private final CookingProof.Source proofs;

    @org.springframework.beans.factory.annotation.Autowired
    public RecipeNotebook(JdbcTemplate db, PlatformTransactionManager manager, ObjectMapper json,
                          UserPreferenceAppService preferences, IngredientCatalogAppService catalog,
                          FamilyQueryApi families, @Value("${gudu.recipe.notebook.enabled:false}") boolean enabled) {
        this(db,manager,json,preferences,catalog,families,enabled,null);
    }

    RecipeNotebook(JdbcTemplate db, PlatformTransactionManager manager, ObjectMapper json,
                   UserPreferenceAppService preferences, IngredientCatalogAppService catalog,
                   FamilyQueryApi families, boolean enabled, CookingProof.Source proofs) {
        this.proofs = proofs;
        this.db = db;
        this.tx = new TransactionTemplate(manager);
        this.json = json;
        this.preferences = preferences;
        this.catalog = catalog;
        this.families = families;
        this.enabled = enabled;
    }

    private static void require(boolean ok) {
        if (!ok) throw new IllegalArgumentException("记录不可用或版本已变化");
    }

    private <T> T run(Function<Actor,T> action) {
        var c = TenantContextHolder.get();
        require(enabled && c != null && c.familyId() != null && c.accountId() != null && c.profileId() != null);
        return tx.execute(status -> {
            require(!db.queryForList("SELECT id FROM family WHERE id=? AND status='ACTIVE' FOR UPDATE",
                    Long.class,c.familyId()).isEmpty());
            var actors = db.query("""
                    SELECT m.id,m.role FROM family_membership m
                    JOIN account a ON a.id=m.account_id AND a.status='ACTIVE' AND a.deleted_at IS NULL
                    JOIN member p ON p.family_id=m.family_id AND p.account_id=m.account_id
                    WHERE m.family_id=? AND m.account_id=? AND p.id=? AND p.deleted=0
                    AND p.name <> '已注销成员' FOR UPDATE
                    """, (rs,n) -> new Actor(c.familyId(),c.accountId(),c.profileId(),
                    rs.getLong(1),"OWNER".equals(rs.getString(2))),c.familyId(),c.accountId(),c.profileId());
            require(actors.size()==1);
            return action.apply(actors.get(0));
        });
    }

    public Entry remember(String request,String category,String text,boolean confirmed) {
        return run(a -> insert(a,PERSONAL,request,category,"ACTIVE",PersonalRules.confirm(category,text,confirmed)));
    }
    public Entry propose(String request,String text,boolean independentCopyConfirmed) {
        return run(a -> insert(a,FAMILY,request,"SHARED","PENDING",FamilyRules.propose(text,independentCopyConfirmed)));
    }
    public Entry create(String request,boolean requested,String main,List<String> available) {
        return run(a -> insert(a,DRAFT,request,"CREATION","UNVERIFIED",
                encode(DraftRules.create(requested,main,available,this::ingredient))));
    }

    private String ingredient(String name) {
        var item = catalog.findPublicByNameOrAlias(name);
        return item == null || item.getFamilyId()!=null || !Integer.valueOf(1).equals(item.getEdible())
                ? null : item.getName();
    }
    // Only server-side catalogue lookups bind a revision. Ignore IDs supplied on edit.
    private DraftRules.Draft bind(DraftRules.Draft value) {
        var ids = value.ingredients().stream().map(line -> {
            String name = line.substring(0,line.indexOf(':'));
            var food = catalog.findPublicByNameOrAlias(name);
            if (food == null || !name.equals(food.getName()) || food.getFamilyId()!=null
                    || !Integer.valueOf(1).equals(food.getEdible()) || food.getId()==null || food.getId()<=0)
                throw new IllegalArgumentException("请重新核对食材：" + name);
            return food.getId();
        }).toList();
        return new DraftRules.Draft(value.title(),value.ingredients(),value.steps(),value.available(),
                value.missing(),value.unknown(),ids);
    }

    private String encode(DraftRules.Draft value) {
        try { return json.writeValueAsString(bind(value)); }
        catch (JsonProcessingException ex) { throw new IllegalArgumentException("草稿格式错误"); }
    }
    public DraftRules.Draft draft(long id) {
        try { return json.readValue(get(DRAFT,id).body(),DraftRules.Draft.class); }
        catch (JsonProcessingException ex) { throw new IllegalArgumentException("草稿格式错误"); }
    }

    private Entry insert(Actor a,Kind kind,String request,String category,String state,String body) {
        if (kind!=DRAFT) require(MemoryAdvice.safe(body));
        require(request!=null && request.matches("[a-z0-9_-]{1,64}"));
        String lookup = "SELECT * FROM "+kind.table+" WHERE family_id=? AND account_id=? AND request_id=?";
        var rows = db.query(lookup,MAPPER,a.family,a.account,request);
        if (!rows.isEmpty()) {
            Row row = rows.get(0);
            require(row.mine(a) && row.entry.version==1 && category.equals(row.entry.category)
                    && body.equals(row.entry.body));
            return row.entry;
        }
        db.update("INSERT INTO "+kind.table+
                " (family_id,account_id,profile_id,membership_id,request_id,category,state,body) VALUES(?,?,?,?,?,?,?,?)",
                a.family,a.account,a.profile,a.membership,request,category,state,body);
        return db.queryForObject(lookup,MAPPER,a.family,a.account,request).entry;
    }

    // 家庭可见性同时依赖提交时的成员关系和当前有效身份，重新加入不会恢复旧授权。
    private String visible(Kind kind,Actor a,boolean forUse) {
        if (kind!=FAMILY) return " AND n.profile_id="+a.profile+" AND n.account_id="+a.account
                +" AND n.membership_id="+a.membership+" AND n.state<>'DELETED'";
        String pending = forUse ? "" : " OR (n.state='PENDING' AND "
                +(a.owner ? "1=1" : "n.profile_id="+a.profile)+")";
        return """
                 AND EXISTS (SELECT 1 FROM family_membership s JOIN account a ON a.id=s.account_id
                   JOIN member p ON p.id=n.profile_id AND p.account_id=a.id AND p.family_id=s.family_id
                   WHERE s.family_id=n.family_id AND s.id=n.membership_id AND s.account_id=n.account_id
                   AND p.deleted=0 AND p.name<>'已注销成员' AND a.status='ACTIVE' AND a.deleted_at IS NULL)
                 AND ((n.state='ACTIVE' AND EXISTS (SELECT 1 FROM family_membership o
                   JOIN account c ON c.id=o.account_id WHERE o.family_id=n.family_id
                   AND o.account_id=n.approver_id AND o.role='OWNER' AND c.status='ACTIVE' AND c.deleted_at IS NULL))
                """+pending+")";
    }

    public <T> T guarded(Runnable verify,java.util.function.Supplier<T> action) {
        return run(a -> {
            verify.run();
            T result = action.get();
            verify.run();
            return result;
        });
    }

    public record Listed(long id,long version,String category,String state,String body,boolean mine) {
        @Override public String toString() { return "Listed[" + id + "]"; }
    }

    public List<Listed> management(Kind kind,int offset,int limit) {
        return run(a -> {
            require(offset>=0 && limit>0 && limit<=50);
            return db.query("SELECT n.* FROM "+kind.table+" n WHERE n.family_id=?"+visible(kind,a,false)
                    +" ORDER BY n.id DESC LIMIT ? OFFSET ?",MAPPER,a.family,limit,offset)
                    .stream().map(r -> new Listed(r.entry.id,r.entry.version,r.entry.category,
                            r.entry.state,r.entry.body,r.mine(a))).toList();
        });
    }

    public List<String> publicFoods(List<String> names) {
        return run(a -> names.stream().filter(n -> n.equals(ingredient(n))).toList());
    }

    public Entry generated(String request,DraftRules.Draft value,Runnable verify) {
        return run(a -> {
            verify.run();
            var draft = DraftRules.edit(value,this::ingredient);
            require(draft.unknown().isEmpty());
            return insert(a,DRAFT,request,"GENERATED","UNVERIFIED",encode(draft));
        });
    }

    public long saveDish(long id,long revision,Runnable verify,Function<DraftRules.Draft,Long> write) {
        return run(a -> {
            verify.run();
            Entry entry = load(a,DRAFT,id).entry;
            require(entry.version==revision);
            var prior = db.queryForList("""
                    SELECT dish_id FROM recipe_draft_save WHERE family_id=? AND account_id=? AND profile_id=?
                    AND draft_id=? AND revision=?
                    """,Long.class,a.family,a.account,a.profile,id,revision);
            if (!prior.isEmpty()) return prior.get(0);
            var value = checked(entry);
            Long dishId = write.apply(value);
            require(dishId!=null && dishId>0);
            verify.run();
            db.update("""
                    INSERT INTO recipe_draft_save(family_id,account_id,profile_id,draft_id,revision,dish_id)
                    VALUES(?,?,?,?,?,?)
                    """,a.family,a.account,a.profile,id,revision,dishId);
            return dishId;
        });
    }

    public List<Entry> list(Kind kind,int offset,int limit,boolean forUse) {
        return run(a -> {
            require(offset>=0 && limit>0 && limit<=50);
            if (forUse && kind==DRAFT) return List.of();
            if (forUse && !PersonalRules.readable(true,true,preferences.personalizedRecommendEnabled(a.account))) {
                return List.of();
            }
            return db.query("SELECT n.* FROM "+kind.table+" n WHERE n.family_id=?"+visible(kind,a,forUse)
                    +" ORDER BY n.id DESC LIMIT ? OFFSET ?",MAPPER,a.family,limit,offset)
                    .stream().map(Row::entry).toList();
        });
    }

    public Entry get(Kind kind,long id) {
        return run(a -> load(a,kind,id).entry);
    }

    private Row load(Actor a,Kind kind,long id) {
        var rows = db.query("SELECT n.* FROM "+kind.table+" n WHERE n.family_id=? AND n.id=?"
                +visible(kind,a,false),MAPPER,a.family,id);
        require(rows.size()==1);
        Row row = rows.get(0);
        require(kind==FAMILY ? FamilyRules.visible(row.entry.state,row.mine(a),a.owner,false)
                : row.mine(a));
        return row;
    }

    public Entry revise(long id,long version,String text,boolean confirmed) {
        return run(a -> {
            Entry old = load(a,PERSONAL,id).entry;
            return update(a,PERSONAL,old,version,"ACTIVE",PersonalRules.confirm(old.category,text,confirmed));
        });
    }
    public Entry edit(long id,long version,DraftRules.Draft draft) {
        return run(a -> {
            Entry old = load(a,DRAFT,id).entry;
            return update(a,DRAFT,old,version,"UNVERIFIED",encode(DraftRules.edit(draft,this::ingredient)));
        });
    }
    public Entry decide(long id,long version,boolean approve) {
        return run(a -> {
            Entry old = load(a,FAMILY,id).entry;
            String state = FamilyRules.decide(old.state,a.owner,approve);
            return update(a,FAMILY,old,version,state,approve ? old.body : null);
        });
    }
    private Entry update(Actor a,Kind kind,Entry old,long version,String state,String body) {
        require(old.version==version);
        if (kind!=DRAFT && body!=null) require(MemoryAdvice.safe(body));
        if (kind==DRAFT) {
            if (body==null) {
                db.update("DELETE FROM recipe_draft_proof WHERE family_id=? AND draft_id=?",a.family,old.id);
                db.update("DELETE FROM recipe_draft_save WHERE family_id=? AND draft_id=?",a.family,old.id);
            }
            else db.update("UPDATE recipe_draft_proof SET state='REVOKED' WHERE family_id=? AND draft_id=? AND revision=?",
                    a.family,old.id,version);
        }
        require(db.update("UPDATE "+kind.table+" SET state=?,body=?,category=?,version=version+1,approver_id=?"
                +" WHERE family_id=? AND id=? AND version=? AND state<>'DELETED'",
                state,body,body==null ? "REMOVED" : old.category,kind==FAMILY && body!=null ? a.account : null,a.family,old.id,version)==1);
        return new Entry(old.id,version+1,old.category,state,body);
    }
    public void delete(Kind kind,long id,long version) {
        run(a -> {
            var rows = db.query("SELECT * FROM "+kind.table+" WHERE family_id=? AND id=?",MAPPER,a.family,id);
            require(rows.size()==1);
            Row row = rows.get(0);
            if (kind==FAMILY) FamilyRules.requireWithdrawal(row.mine(a),a.owner);
            else require(row.mine(a));
            if (!"DELETED".equals(row.entry.state)) update(a,kind,row.entry,version,"DELETED",null);
            return null;
        });
    }

    /** 按请求读取当前有效偏好，不从历史、草稿或聊天中自动保存。 */
    public MemoryAdvice.Advice advise(String input, MemoryAdvice.Audience audience) {
        return run(a -> {
            if (audience == null || !preferences.personalizedRecommendEnabled(a.account)
                    || !MemoryAdvice.safe(input)) return new MemoryAdvice.Advice(null,List.of());
            // 对非本人餐次，个人记录只用于判别本人候选是否重复，不进入餐次建议。
            var personal = usable(a,PERSONAL);
            var shared = audience == MemoryAdvice.Audience.SELF || audience == MemoryAdvice.Audience.HOUSEHOLD
                    ? usable(a,FAMILY) : List.<Entry>of();
            return MemoryAdvice.evaluate(input,audience,personal,shared);
        });
    }

    private List<Entry> usable(Actor a,Kind kind) {
        return db.query("SELECT n.* FROM "+kind.table+" n WHERE n.family_id=?"+visible(kind,a,true)
                +" ORDER BY n.id DESC",MAPPER,a.family).stream().map(Row::entry)
                .filter(entry -> MemoryAdvice.safe(entry.body)).toList();
    }

    public static final class IngredientChanged extends IllegalArgumentException {
        private IngredientChanged(String detail) {
            super(detail + "，请编辑草稿并重新确认食材");
        }
    }

    private DraftRules.Draft checked(Entry entry) {
        try {
            var stored = json.readValue(entry.body,DraftRules.Draft.class);
            if (stored.ingredientIds()==null || stored.ingredientIds().size()!=stored.ingredients().size())
                throw new IngredientChanged("旧草稿缺少食材编号");
            var current = bind(DraftRules.edit(stored,this::ingredient));
            for (int i=0; i<current.ingredients().size(); i++) {
                String original = stored.ingredients().get(i);
                if (!original.equals(current.ingredients().get(i)))
                    throw new IngredientChanged(original + " 当前匹配为 " + current.ingredients().get(i));
                if (!current.ingredientIds().get(i).equals(stored.ingredientIds().get(i)))
                    throw new IngredientChanged(original + " 的目录编号已变化");
            }
            return current;
        } catch (JsonProcessingException ex) {
            throw new IllegalArgumentException("草稿格式错误");
        }
    }

    public List<String> quality(long draftId) {
        return run(a -> DraftQuality.issues(checked(load(a,DRAFT,draftId).entry)));
    }

    private DraftRules.Draft eligible(Actor a, Entry entry, long version, String proof) {
        require(entry.version == version);
        var value = checked(entry);
        require(DraftQuality.issues(value).isEmpty());
        CookingProof.verify(proofs,proof,a.family,a.account,a.profile,entry.id,version);
        return value;
    }

    private static final String CURRENT_PROOF = """
            FROM recipe_draft_proof WHERE family_id=? AND account_id=? AND profile_id=?
            AND draft_id=? AND revision=? AND state IN ('BOUND','CONFIRMED')
            """;

    public void bind(long id,long version,String proof) {
        run(a -> {
            eligible(a,load(a,DRAFT,id).entry,version,proof);
            require(db.queryForObject("SELECT COUNT(*) "+CURRENT_PROOF,Integer.class,
                    a.family,a.account,a.profile,id,version)==0);
            require(db.queryForObject("SELECT COUNT(*) FROM recipe_draft_proof WHERE family_id=? AND proof_id=?",
                    Integer.class,a.family,proof)==0);
            db.update("""
                    INSERT INTO recipe_draft_proof(family_id,account_id,profile_id,draft_id,revision,proof_id,state)
                    VALUES (?,?,?,?,?,?,'BOUND')
                    """,a.family,a.account,a.profile,id,version,proof);
            return null;
        });
    }

    public void confirm(long id,long version,String proof,boolean confirmed) {
        run(a -> {
            require(confirmed);
            eligible(a,load(a,DRAFT,id).entry,version,proof);
            require(db.update("""
                    UPDATE recipe_draft_proof SET state='CONFIRMED' WHERE family_id=? AND account_id=?
                    AND profile_id=? AND draft_id=? AND revision=? AND proof_id=? AND state='BOUND'
                    """,a.family,a.account,a.profile,id,version,proof)==1);
            return null;
        });
    }

    public void revoke(long id,long version,String proof) {
        run(a -> {
            require(load(a,DRAFT,id).entry.version==version);
            require(db.update("""
                    UPDATE recipe_draft_proof SET state='REVOKED' WHERE family_id=? AND account_id=?
                    AND profile_id=? AND draft_id=? AND revision=? AND proof_id=? AND state IN ('BOUND','CONFIRMED')
                    """,a.family,a.account,a.profile,id,version,proof)==1);
            return null;
        });
    }

    /** 仅供本人查看，不是检索或推荐入口。 */
    public java.util.Optional<DraftRules.Draft> candidate(long id) {
        return run(a -> {
            Entry entry = load(a,DRAFT,id).entry;
            var active = db.queryForList("SELECT proof_id "+CURRENT_PROOF+" AND state='CONFIRMED'",
                    String.class,a.family,a.account,a.profile,id,entry.version);
            if (active.isEmpty()) return java.util.Optional.empty();
            require(active.size()==1);
            return java.util.Optional.of(eligible(a,entry,entry.version,active.get(0)));
        });
    }


    @EventListener
    void transferred(OwnershipTransferred e) {
        db.update("UPDATE recipe_family_memory"+CLEAR+" WHERE family_id=? AND state='ACTIVE'",e.familyId());
    }
    @EventListener
    void left(MemberLeft e) {
        db.update("DELETE FROM recipe_draft_proof WHERE family_id=? AND account_id=?",e.familyId(),e.accountId());
        db.update("DELETE FROM recipe_draft_save WHERE family_id=? AND account_id=?",e.familyId(),e.accountId());
        for (Kind k : Kind.values()) db.update("UPDATE "+k.table+ CLEAR
                +" WHERE family_id=? AND account_id=? AND state<>'DELETED'",e.familyId(),e.accountId());
    }
    @EventListener
    void dissolved(FamilyDissolved e) {
        db.update("DELETE FROM recipe_draft_proof WHERE family_id=?",e.familyId());
        db.update("DELETE FROM recipe_draft_save WHERE family_id=?",e.familyId());
        for (Kind k : Kind.values()) db.update("UPDATE "+k.table+CLEAR
                +" WHERE family_id=? AND state<>'DELETED'",e.familyId());
    }
    @Override public String name() { return "菜谱记忆与创作草稿清理"; }
    @Override public String erase(Long accountId) {
        require(accountId!=null && TenantContextHolder.isSystem());
        return tx.execute(status -> {
            for (Long profile : families.profileIdsOf(accountId)) {
                db.update("DELETE FROM recipe_draft_proof WHERE account_id=? AND profile_id=?",accountId,profile);
                db.update("DELETE FROM recipe_draft_save WHERE account_id=? AND profile_id=?",accountId,profile);
                for (Kind k : Kind.values()) db.update("UPDATE "+k.table+CLEAR
                        +" WHERE account_id=? AND profile_id=? AND state<>'DELETED'",accountId,profile);
            }
            return "菜谱记忆与创作草稿已清理";
        });
    }
}
