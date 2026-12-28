package com.gudu.xsd.modules.agent.recipe;

import com.fasterxml.jackson.databind.*;
import com.gudu.xsd.common.domain.DomainException;
import com.gudu.xsd.modules.mealplan.application.DayPlanner;
import com.gudu.xsd.modules.mealplan.application.DayPlanner.*;
import com.gudu.xsd.modules.mealplan.application.DaySource;
import com.gudu.xsd.modules.menu.DayMenus;
import com.gudu.xsd.modules.shopping.DayShopping;
import com.gudu.xsd.modules.shopping.DayShopping.Line;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import javax.sql.DataSource;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import java.util.function.Function;

/** All task mutations lock the same task first. No model or external call in this transaction. */
public final class DayActions {
    public enum Kind { MENU, SHOPPING }
    public record Ref(long task, Kind kind, int revision) {}
    public record Preview(Plan plan, List<Need> needs, List<Line> checked, Long targetList,
                          Ref menu, Ref shopping, long expires, Map<Long,String> unitNames) {
        public Preview { unitNames=Map.copyOf(unitNames); }
    }
    public record Result(Ref ref, String state, List<Long> ids, String undoTicket, long expires) {}
    private record Form(Request request, List<Line> lines, boolean verifyStock, Long targetRevision,
                        Map<Long,String> unitNames) {}
    private record Saved(Ref ref, long epoch, String hash, String payload, String state, long expires,
                         String confirm, String undo, String ticket, String result, String ids) {}
    private record Outcome(List<Long> ids, DayMenus.Receipt menus, DayShopping.Receipt shopping) {}
    private static final long TTL = Duration.ofMinutes(5).toMillis();
    private static final String OWNER = "family_id=? and account_id=? and member_id=?";
    private static final String SCOPE = OWNER+" and task_id=? and action_kind=?";
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules()
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
    private final JdbcTemplate sql;
    private final TransactionTemplate tx;
    private final RecipeGate gate;
    private final Clock clock;
    private final DaySource source;
    private final DayPlanner planner = new DayPlanner();
    private final DayMenus menus;
    private final DayShopping shopping;
    private final DayUndoGuard guard;

    DayActions(DataSource ds, RecipeGate gate, Clock clock, DaySource source, DayMenus menus, DayShopping shopping,
               DayUndoGuard guard) {
        this.guard=Objects.requireNonNull(guard);
        this.gate=gate;
        this.clock=clock;
        this.source=source;
        this.menus=menus;
        this.shopping=shopping;
        sql=new JdbcTemplate(ds);
        tx=new TransactionTemplate(new DataSourceTransactionManager(ds));
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_SERIALIZABLE);
    }

    private String encode(Object value) {
        try { return json.writeValueAsString(value); }
        catch (Exception ex) { throw new DomainException("操作编码失败"); }
    }

    private <T> T decode(String value, Class<T> type) {
        try { return json.readValue(value,type); }
        catch (Exception ex) { throw stale(); }
    }

    String hash(Object data) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(data))); }
        catch (Exception e) { throw new DomainException("无法校验操作"); }
    }

    private static DomainException stale() { return new DomainException("操作已失效，请重新预览"); }

    private String fingerprint(Snapshot s, Plan p, Kind kind) {
        var members=s.members().stream().map(m -> Arrays.asList(m.id(),new TreeSet<>(m.allergies()),
                new TreeSet<>(m.audiences()),m.sodiumMaxMg())).toList();
        // A separate shopping submission must never invalidate an otherwise unchanged menu.
        var inputs=new ArrayList<Object>(List.of(s.recipes(),s.stock(),s.stockAvailable(),members,p));
        if (kind==Kind.SHOPPING) inputs.add(Arrays.asList(s.shoppingListId(),s.existing(),s.shoppingState()));
        return hash(inputs);
    }

    private <T> T locked(long task, boolean cancel, Function<Map<Kind,Saved>,T> body) {
        // Only a confirmed rollback may replay a short, local transaction. A lost response
        // after commit is recovered via the bound receipt, never by an unguarded second write.
        try {
            return transact(task,cancel,body);
        } catch (org.springframework.dao.PessimisticLockingFailureException contention) {
            return transact(task,cancel,body);
        }
    }

    private <T> T transact(long task, boolean cancel, Function<Map<Kind,Saved>,T> body) {
        return tx.execute(status -> {
            var t=RecipeGate.actor();
            var states=sql.queryForList("select state from recipe_task where "+OWNER+" and id=? for update",
                    String.class,t.familyId(),t.accountId(),t.profileId(),task);
            if (states.size()!=1 || (!cancel && !"ACTIVE".equals(states.get(0)))) throw stale();
            gate.membership(true);
            Map<Kind,Saved> rows=new EnumMap<>(Kind.class);
            sql.query("select * from recipe_day_action where "+OWNER+" and task_id=? order by action_kind for update",
                    (org.springframework.jdbc.core.RowCallbackHandler) r -> {
                        Kind k=Kind.valueOf(r.getString("action_kind"));
                        rows.put(k,new Saved(new Ref(task,k,r.getInt("revision")),r.getLong("gate_version"),
                                r.getString("source_hash"),r.getString("payload"),r.getString("state"),
                                r.getLong("expires_ms"),r.getString("confirm_key"),r.getString("undo_key"),
                                r.getString("undo_ticket"),r.getString("result_data"),r.getString("result_ids")));
                    },t.familyId(),t.accountId(),t.profileId(),task);
            return body.apply(rows);
        });
    }

    private void update(Ref ref,String fields,Object... values) {
        var t=RecipeGate.actor();
        var args=new ArrayList<>(Arrays.asList(values));
        args.addAll(List.of(t.familyId(),t.accountId(),t.profileId(),ref.task(),ref.kind().name(),ref.revision()));
        if (sql.update("update recipe_day_action set "+fields+" where "+SCOPE+" and revision=?",args.toArray())!=1)
            throw stale();
    }

    private Ref store(long task,Kind k,Saved old,long epoch,long expires,Form form,Snapshot s,Plan p) {
        var t=RecipeGate.actor();
        var ref=new Ref(task,k,old==null ? 1 : old.ref.revision()+1);
        String digest=fingerprint(s,p,k);
        if (old==null) {
            sql.update("""
                insert into recipe_day_action(family_id,account_id,member_id,task_id,action_kind,
                  revision,gate_version,source_hash,payload,state,expires_ms)
                values(?,?,?,?,?,1,?,?,?,'PENDING',?)
                """,t.familyId(),t.accountId(),t.profileId(),task,k.name(),epoch,digest,encode(form),expires);
        } else {
            if (!old.state.equals("PENDING") || epoch!=old.epoch || old.expires<=clock.millis()) throw stale();
            update(old.ref,"revision=?,source_hash=?,payload=?,expires_ms=?",ref.revision(),digest,encode(form),expires);
        }
        return ref;
    }

    Preview create(long task,long epoch,Request q,Snapshot s,Plan plan,List<Need> needs,boolean buy) {
        return locked(task,false, rows -> {
            if (!rows.isEmpty()) throw stale();
            gate.require(epoch,true,buy,true);
            boolean degraded=buy && !s.stockAvailable();
            var fresh=source.load(q,true,buy && !degraded);
            if (degraded) {
                // Preserve only the verified menu. Unavailable inventory can never authorize an order.
                if (!s.recipes().equals(fresh.recipes()) || !s.members().equals(fresh.members())
                        || !plan.equals(planner.plan(q,fresh))) throw stale();
            } else if (!s.equals(fresh)) throw stale();
            var t=RecipeGate.actor();
            guard.prune(clock.millis());
            sql.update("update recipe_day_action set payload=null,result_data=null,undo_ticket=null where "+OWNER
                    +" and expires_ms<=? and (payload is not null or result_data is not null) limit 20",
                    t.familyId(),t.accountId(),t.profileId(),clock.millis());
            return preview(task,epoch,q,fresh,plan,needs,buy && !degraded,rows,List.of(),true);
        });
    }

    private Long bindTarget(Long id) {
        if (id==null) return null;
        var family=RecipeGate.actor().familyId();
        sql.update("""
                insert into recipe_day_target(family_id,list_id) values(?,?)
                on duplicate key update list_id=list_id
                """,family,id);
        return sql.queryForObject("select revision from recipe_day_target where family_id=? and list_id=? for update",
                Long.class,family,id);
    }

    private void advanceTarget(Form form) {
        var id=form.request.shoppingListId();
        if (id==null) return;
        if (form.targetRevision==null || sql.update("""
                update recipe_day_target set revision=revision+1
                where family_id=? and list_id=? and revision=?
                """,RecipeGate.actor().familyId(),id,form.targetRevision)!=1) throw stale();
    }

    private Preview preview(long task,long epoch,Request q,Snapshot s,Plan plan,List<Need> needs,
                            boolean buy,Map<Kind,Saved> rows,List<Line> checked,boolean changeMenu) {
        long expires=clock.millis()+TTL;
        boolean empty=plan.meals().values().stream().allMatch(List::isEmpty);
        Form form=new Form(q,List.copyOf(checked),buy || (q.noPurchase() && q.available().isEmpty()),
                !empty && buy && s.stockAvailable() ? bindTarget(q.shoppingListId()) : null,
                checked.isEmpty() ? Map.of() : shopping.validateLines(checked));
        if (empty && !rows.isEmpty()) throw new DomainException("请选择至少一道菜或取消");
        Ref menu=null, purchase=null;
        if (!empty && changeMenu) menu=store(task,Kind.MENU,rows.get(Kind.MENU),epoch,expires,form,s,plan);
        if (!empty && buy && !q.noPurchase() && s.stockAvailable())
            purchase=store(task,Kind.SHOPPING,rows.get(Kind.SHOPPING),epoch,expires,form,s,plan);
        Set<Long> elsewhere=purchase==null ? Set.of()
                : shopping.elsewhere(q.shoppingListId(),needs.stream().map(Need::ingredientId).toList());
        var display=needs.stream().map(n -> elsewhere.contains(n.ingredientId())
                ? new Need(n.ingredientId(),n.name(),n.stock(),n.selectable(),n.selected(),n.origins(),
                        n.quantity(),n.unit(),n.reason()+"，其他采购单也有未买项") : n).toList();
        return new Preview(plan,display,form.lines,q.shoppingListId(),menu,purchase,expires,form.unitNames);
    }

    private Saved current(Map<Kind,Saved> rows,Ref ref) {
        var a=rows.get(ref.kind());
        if (a==null || !a.ref.equals(ref)) throw stale();
        return a;
    }
    private Form pending(Saved a) {
        if (!a.state.equals("PENDING") || a.expires<=clock.millis()) throw stale();
        return decode(a.payload,Form.class);
    }

    public Preview editMenu(Ref ref,int people,Map<String,List<Long>> selected) {
        if (ref.kind()!=Kind.MENU) throw stale();
        return locked(ref.task(),false,rows -> {
            var a=current(rows,ref);
            var old=pending(a).request;
            var shop=rows.get(Kind.SHOPPING);
            boolean buy=shop!=null && shop.state.equals("PENDING");
            gate.require(a.epoch,true,buy,true);
            if (selected==null || !old.counts().keySet().equals(selected.keySet())) throw stale();
            var q=new Request(old.date(),people,old.counts(),old.maxDishMinutes(),old.maxMealMinutes(),
                    old.forbidden(),old.available(),old.noPurchase(),old.candidates(),selected,
                    old.shoppingListId(),old.preferences(),old.memberIds(),old.requirements());
            var s=source.load(q,true,buy);
            var p=planner.plan(q,s);
            if (!p.meals().equals(selected)) throw stale();
            return preview(ref.task(),a.epoch,q,s,p,buy?planner.needs(p,s):List.of(),buy,rows,List.of(),true);
        });
    }

    public Preview select(Ref ref,List<Line> selection) {
        if (ref.kind()!=Kind.SHOPPING) throw stale();
        if (selection==null || selection.stream().anyMatch(Objects::isNull)) throw stale();
        var checked=List.copyOf(selection);
        return locked(ref.task(),false,rows -> {
            var a=current(rows,ref);
            var q=pending(a).request;
            gate.require(a.epoch,true,true,true);
            var s=source.load(q,true,true);
            var p=planner.plan(q,s);
            if (!a.hash.equals(fingerprint(s,p,ref.kind()))) throw stale();
            var needs=planner.needs(p,s);
            validate(needs,checked);
            return preview(ref.task(),a.epoch,q,s,p,needs,true,rows,checked,false);
        });
    }

    private static void validate(List<Need> needs,List<Line> lines) {
        Set<Long> allowed=new HashSet<>();
        for (var n : needs) if (n.selectable()) allowed.add(n.ingredientId());
        for (var l : lines) {
            if (!allowed.remove(l.ingredientId()) || (l.amount()==null)!=(l.unitId()==null)
                    || (l.amount()!=null && (l.amount().signum()<=0 || l.unitId()<=0))) throw stale();
        }
    }
    public void cancel(Ref ref) {
        locked(ref.task(),true,rows -> {
            var a=current(rows,ref);
            if (a.state.equals("CANCELLED")) return null;
            pending(a);
            update(ref,"state='CANCELLED',payload=null");
            return null;
        });
    }

    private String key(String k) {
        if (k==null || k.isBlank() || k.length()>128) throw stale();
        return hash(k);
    }

    public Result confirm(Ref ref,String key) {
        String digest=key(key);
        return locked(ref.task(),false, rows -> {
            var a=current(rows,ref);
            boolean buy=ref.kind()==Kind.SHOPPING;
            gate.require(a.epoch,true,buy,true);
            if (a.confirm!=null) {
                if (!digest.equals(a.confirm)) throw stale();
                return result(a);
            }
            var form=pending(a);
            var q=form.request;
            var s=source.load(q,true,buy,form.verifyStock);
            var p=planner.plan(q,s);
            if (!a.hash.equals(fingerprint(s,p,ref.kind())) || clock.millis()>=a.expires) throw stale();
            Outcome outcome;
            if (buy) {
                if (form.lines.isEmpty() || !s.stockAvailable() || q.noPurchase()) throw stale();
                validate(planner.needs(p,s),form.lines);
                advanceTarget(form);
                var receipt=shopping.append(q.shoppingListId(),form.lines,q.date(),
                        form.unitNames==null ? Map.of() : form.unitNames);
                outcome=new Outcome(List.of(receipt.after().listId()),null,receipt);
            } else {
                var selected=new LinkedHashMap<String,List<Long>>();
                p.meals().forEach((meal,ids) -> { if (!ids.isEmpty()) selected.put(meal,ids); });
                if (selected.isEmpty()) throw stale();
                var receipt=menus.create(p.date(),p.people(),selected);
                outcome=new Outcome(receipt.menus().stream().map(DayMenus.MenuState::id).toList(),receipt,null);
            }
            String ticket=UUID.randomUUID().toString();
            long until=clock.millis()+TTL;
            guard.protect(ref.task(),until,outcome.ids,outcome.shopping);
            if (clock.millis()>=a.expires) throw stale();
            update(ref,"state='DONE',confirm_key=?,payload=null,result_data=?,result_ids=?,undo_ticket=?,expires_ms=?",
                    digest,encode(outcome),encode(outcome.ids),ticket,until);
            return new Result(ref,"DONE",outcome.ids,ticket,until);
        });
    }

    private Result result(Saved a) {
        var ids=a.ids==null ? List.<Long>of() : List.of(decode(a.ids,Long[].class));
        String ticket="DONE".equals(a.state) && a.expires>clock.millis()?a.ticket:null;
        return new Result(a.ref,a.state,ids,ticket,a.expires);
    }

    public Result status(Ref ref) {
        return locked(ref.task(),false,rows -> {
            var a=current(rows,ref);
            gate.require(a.epoch,true,ref.kind()==Kind.SHOPPING,true);
            if (a.state.equals("PENDING") && clock.millis()>=a.expires) throw stale();
            return result(a);
        });
    }

    public Result undo(Ref ref,String ticket,String key) {
        String digest=key(key);
        return locked(ref.task(),false,rows -> {
            var a=current(rows,ref);
            gate.require(a.epoch,true,ref.kind()==Kind.SHOPPING,true);
            if (ticket==null || !ticket.equals(a.ticket)) throw stale();
            if (digest.equals(a.undo)) return result(a);
            if (!a.state.equals("DONE") || a.expires<=clock.millis()) throw stale();
            var outcome=decode(a.result,Outcome.class);
            if (ref.kind()==Kind.MENU) menus.undo(outcome.menus);
            else shopping.undo(outcome.shopping);
            guard.consume(ref.task(),clock.millis(),outcome.ids,outcome.shopping);
            update(ref,"state='UNDONE',undo_key=?,result_data=?",digest,encode(new Outcome(outcome.ids,null,null)));
            return new Result(ref,"UNDONE",outcome.ids,null,a.expires);
        });
    }
}
