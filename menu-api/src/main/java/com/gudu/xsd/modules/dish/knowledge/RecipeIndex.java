package com.gudu.xsd.modules.dish.knowledge;

import static com.gudu.xsd.modules.dish.knowledge.Recipe.*;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.*;
import java.util.function.BooleanSupplier;

/** PostgreSQL 内每道菜整组提交，保留删除水位；不保存正文。 */
@Component
class RecipeIndex {
    private final JdbcTemplate pg;
    private final TransactionTemplate tx;

    RecipeIndex(@Qualifier("pgVectorJdbcTemplate") JdbcTemplate pg) {
        this.pg = pg;
        this.tx =
                new TransactionTemplate(
                        new DataSourceTransactionManager(
                                Objects.requireNonNull(pg.getDataSource())));
    }

    boolean isolated() {
        String name = pg.queryForObject("select current_database()", String.class);
        return name != null && name.endsWith("_recipe_eval");
    }

    /** 所有向量已在事务外计算。临时表随事务销毁，运行时无需修改持久表。 */
    <T> T sandbox(java.util.function.Supplier<T> body) {
        if (!isolated()) throw new IllegalStateException("评测专库未配置");
        return tx.execute(
                s -> {
                    pg.execute(
                            "create temporary table recipe_watermark (like public.recipe_watermark"
                                    + " including all) on commit drop");
                    pg.execute(
                            "create temporary table recipe_chunk (like public.recipe_chunk"
                                    + " including all) on commit drop");
                    if (!Boolean.TRUE.equals(
                            pg.queryForObject(
                                    """
select 'recipe_chunk'::regclass = 'pg_temp.recipe_chunk'::regclass
   and 'recipe_watermark'::regclass = 'pg_temp.recipe_watermark'::regclass
""",
                                    Boolean.class))) throw new IllegalStateException("临时表不可见");
                    return body.get();
                });
    }

    String databaseIdentity() {
        return pg.queryForObject(
                "select current_database() || '@' || coalesce(inet_server_addr()::text,'local') ||"
                    + " ':' || coalesce(inet_server_port()::text,'local')",
                String.class);
    }

    long sizeBytes() {
        return pg.queryForObject(
                "select pg_total_relation_size('recipe_chunk') +"
                        + " pg_total_relation_size('recipe_watermark')",
                Long.class);
    }

    record Mark(long revision, String digest, String space, int count, Long family, long version) {
        Mark(long revision, String digest, String space, int count) {
            this(revision, digest, space, count, null, -1);
        }
    }

    record Snapshot(Mark mark, Map<String, String> inputs) {
        Snapshot {
            inputs = Map.copyOf(inputs);
        }
    }

    Snapshot snapshot(long id) {
        Mark m =
                pg
                        .query(
                                "select revision,digest,space_id,chunk_count,family_id,auth_version"
                                    + " from recipe_watermark where dish_id=?",
                                (r, n) ->
                                        new Mark(
                                                r.getLong(1),
                                                r.getString(2),
                                                r.getString(3),
                                                r.getInt(4),
                                                (Long) r.getObject(5),
                                                r.getObject(6) == null ? -1 : r.getLong(6)),
                                id)
                        .stream()
                        .findFirst()
                        .orElse(null);
        // 旧水位未保存家庭字段，只有全部旧分块归属一致时才推导归属。
        if (m != null && m.version() == -1 && SPACE.equals(m.space()) && m.family() == null) {
            var families =
                    pg.query(
                            "select distinct family_id from recipe_chunk where dish_id=?",
                            (r, n) -> (Long) r.getObject(1),
                            id);
            if (families.size() > 1) throw new CloudVectors.Failure("UNVERIFIED");
            if (!families.isEmpty())
                m = new Mark(m.revision(), m.digest(), m.space(), m.count(), families.get(0), -1);
        }
        final Mark mark = m;
        Map<String, String> inputs = new HashMap<>();
        pg.query(
                "select chunk_id,input_hash,revision,space_id,family_id,auth_version from"
                    + " recipe_chunk where dish_id=?",
                (org.springframework.jdbc.core.RowCallbackHandler)
                        r -> {
                            if (mark == null
                                    || r.getLong(3) != mark.revision()
                                    || !Objects.equals(r.getString(4), mark.space())
                                    || !Objects.equals(r.getObject(5), mark.family())
                                    || (r.getObject(6) == null ? -1 : r.getLong(6))
                                            != mark.version())
                                throw new CloudVectors.Failure("UNVERIFIED");
                            String key = r.getString(1), hash = r.getString(2);
                            if (Recipe.spaceV2().equals(mark.space())) {
                                String scope =
                                        mark.family() == null
                                                ? "public/0"
                                                : "family/" + mark.family() + "/" + mark.version();
                                if (!key.startsWith(id + "/v2/" + scope + "/")
                                        || !hash.matches("[0-9a-f]{64}")
                                        || (mark.family() == null
                                                ? mark.version() != 0
                                                : mark.version() <= 0))
                                    throw new CloudVectors.Failure("UNVERIFIED");
                            }
                            inputs.put(key, hash);
                        },
                id);
        if (m == null && !inputs.isEmpty() || m != null && m.count() != inputs.size())
            throw new CloudVectors.Failure("UNVERIFIED");
        return new Snapshot(m, inputs);
    }

    boolean matches(Snapshot s, Recipe r, long version, long revision) {
        if (s == null || s.mark() == null || r == null) return false;
        Mark m = s.mark();
        if (m.revision() != revision
                || !Recipe.spaceV2().equals(m.space())
                || !Objects.equals(m.family(), r.family())
                || m.version() != version
                || !m.digest().equals(r.digestV2(version))) return false;
        var chunks = r.chunksV2(version);
        if (chunks.size() != s.inputs().size()) return false;
        return chunks.stream()
                .allMatch(
                        c ->
                                Recipe.inputHashV2(c.text(), r.family(), version)
                                        .equals(s.inputs().get(c.key())));
    }

    Map<String, float[]> reusable(long id, Long family, long version) {
        Snapshot s = snapshot(id);
        if (s.mark() == null
                || !Recipe.spaceV2().equals(s.mark().space())
                || !Objects.equals(family, s.mark().family())
                || version != s.mark().version()) return new HashMap<>();
        var out = new HashMap<String, float[]>();
        pg.query(
                "select input_hash,embedding::text from recipe_chunk where dish_id=? and space_id=?"
                    + " and family_id is not distinct from ? and auth_version=?",
                (org.springframework.jdbc.core.RowCallbackHandler)
                        r -> {
                            String raw = r.getString(2);
                            String[] nums = raw.substring(1, raw.length() - 1).split(",");
                            if (nums.length != DIM) return;
                            float[] v = new float[DIM];
                            for (int i = 0; i < DIM; i++) v[i] = Float.parseFloat(nums[i]);
                            out.put(r.getString(1), v);
                        },
                id,
                Recipe.spaceV2(),
                family,
                version);
        return out;
    }

    void replace(
            long id,
            long revision,
            String digest,
            Recipe source,
            long version,
            List<Entry> rows,
            Snapshot expected,
            BooleanSupplier valid) {
        writeV2(id, revision, digest, source, version, rows, expected, valid);
    }

    void deleteScoped(long id, long revision, Snapshot expected, BooleanSupplier valid) {
        delete(id, revision, expected, valid);
    }

    void delete(long id, long revision, Snapshot expected, BooleanSupplier valid) {
        writeV2(
                id,
                revision,
                Recipe.hash("removed/" + id + "/" + revision),
                null,
                0,
                List.of(),
                expected,
                valid);
    }

    boolean tombstone(long id, Snapshot s) {
        Mark m = s.mark();
        return m != null
                && Recipe.spaceV2().equals(m.space())
                && (m.family() == null ? m.version() == 0 : m.version() > 0)
                && m.count() == 0
                && s.inputs().isEmpty()
                && m.digest().equals(Recipe.hash("removed/" + id + "/" + m.revision()));
    }

    private boolean replaceable(long id, Snapshot s, Recipe source, long version) {
        if (s.mark() == null || tombstone(id, s)) return true;
        Mark m = s.mark();
        if (source == null) {
            // 删除只接受本系统可识别的旧空间或完整新版水位。
            return Recipe.SPACE.equals(m.space()) && m.version() == -1
                    || Recipe.spaceV2().equals(m.space())
                            && m.version() >= 0
                            && (m.family() == null ? m.version() == 0 : m.version() > 0);
        }
        if (!Objects.equals(m.family(), source.family())) return false;
        if (Recipe.spaceV2().equals(m.space())) return m.version() == version;
        if (!Recipe.SPACE.equals(m.space())
                || m.version() != -1
                || !m.digest().equals(source.digest())) return false;
        var old = source.chunks();
        return old.size() == s.inputs().size()
                && old.stream().allMatch(c -> c.inputHash().equals(s.inputs().get(c.key())));
    }

    private void writeV2(
            long id,
            long revision,
            String digest,
            Recipe source,
            long version,
            List<Entry> rows,
            Snapshot expected,
            BooleanSupplier valid) {
        tx.executeWithoutResult(
                status -> {
                    int inserted =
                            pg.update(
                                    "insert into"
                                        + " recipe_watermark(dish_id,revision,digest,space_id,chunk_count)"
                                        + " values(?,0,?,?,0) on conflict do nothing",
                                    id,
                                    digest,
                                    Recipe.spaceV2());
                    pg.queryForObject(
                            "select revision from recipe_watermark where dish_id=? for update",
                            Long.class,
                            id);
                    Snapshot actual = snapshot(id);
                    boolean fresh =
                            inserted == 1
                                    && expected != null
                                    && expected.mark() == null
                                    && actual.mark() != null
                                    && actual.mark().revision() == 0
                                    && actual.inputs().isEmpty();
                    if (!fresh && !Objects.equals(actual, expected)
                            || actual.mark().revision() > revision
                            || !valid.getAsBoolean()) throw new CloudVectors.Failure("STALE");
                    if (!fresh && !replaceable(id, actual, source, version))
                        throw new CloudVectors.Failure("UNVERIFIED");
                    if (source != null
                            && (source.id() != id || !digest.equals(source.digestV2(version))))
                        throw new IllegalArgumentException();
                    if (source != null) {
                        var expectedChunks = source.chunksV2(version);
                        if (rows.size() != expectedChunks.size()
                                || !new HashSet<>(rows.stream().map(Entry::chunk).toList())
                                        .equals(new HashSet<>(expectedChunks)))
                            throw new CloudVectors.Failure("UNVERIFIED");
                    }
                    pg.update("delete from recipe_chunk where dish_id=?", id);
                    for (Entry row : rows) {
                        if (row.vector().length != DIM) throw new IllegalArgumentException();
                        pg.update(
                                """
insert into recipe_chunk(dish_id,chunk_id,revision,space_id,family_id,auth_version,difficulty,minutes,input_hash,embedding)
values(?,?,?,?,?,?,?,?,?,cast(? as vector))
""",
                                id,
                                row.chunk().key(),
                                revision,
                                Recipe.spaceV2(),
                                source.family(),
                                version,
                                source.difficulty(),
                                source.minutes(),
                                Recipe.inputHashV2(row.chunk().text(), source.family(), version),
                                Arrays.toString(row.vector()));
                    }
                    if (!valid.getAsBoolean()) throw new CloudVectors.Failure("STALE");
                    Long family = source == null ? null : source.family();
                    long auth = version;
                    if (source == null
                            && actual.mark() != null
                            && Recipe.spaceV2().equals(actual.mark().space())) {
                        family = actual.mark().family();
                        auth = actual.mark().version();
                    }
                    pg.update(
                            "update recipe_watermark set"
                                + " revision=?,digest=?,space_id=?,chunk_count=?,family_id=?,auth_version=?"
                                + " where dish_id=?",
                            revision,
                            digest,
                            Recipe.spaceV2(),
                            rows.size(),
                            family,
                            auth,
                            id);
                });
    }

    record Hit(long id, String key, long revision, String digest, double score) {}

    record Entry(Chunk chunk, float[] vector) {}

    Mark mark(long id) {
        return pg
                .query(
                        "select revision,digest,space_id,chunk_count from recipe_watermark where"
                                + " dish_id=?",
                        (r, n) ->
                                new Mark(r.getLong(1), r.getString(2), r.getString(3), r.getInt(4)),
                        id)
                .stream()
                .findFirst()
                .orElse(null);
    }

    Map<String, float[]> reusable(long id) {
        var out = new HashMap<String, float[]>();
        pg.query(
                "select input_hash,embedding::text from recipe_chunk where dish_id=? and"
                        + " space_id=?",
                (org.springframework.jdbc.core.RowCallbackHandler)
                        r -> {
                            var raw = r.getString(2);
                            var numbers = raw.substring(1, raw.length() - 1).split(",");
                            if (numbers.length != DIM) return;
                            float[] vector = new float[DIM];
                            for (int i = 0; i < DIM; i++) vector[i] = Float.parseFloat(numbers[i]);
                            out.put(r.getString(1), vector);
                        },
                id,
                SPACE);
        return out;
    }

    boolean owned(long id, Mark watermark) {
        if (watermark != null && !SPACE.equals(watermark.space())) return false;
        return pg.queryForObject(
                        "select count(*) from recipe_chunk where dish_id=?"
                                + (watermark == null ? "" : " and space_id<>?"),
                        Long.class,
                        watermark == null ? new Object[] {id} : new Object[] {id, SPACE})
                == 0;
    }

    boolean fits(long id, int count, int limit) {
        return count == 0
                || (limit > 0
                        && pg.queryForObject(
                                                "select count(*) from recipe_chunk where"
                                                        + " dish_id<>?",
                                                Long.class,
                                                id)
                                        + count
                                <= limit);
    }

    static boolean accepts(long stored, long incoming) {
        return stored <= incoming;
    }

    void replace(
            long id,
            long revision,
            String digest,
            Recipe source,
            List<Entry> rows,
            BooleanSupplier valid) {
        tx.executeWithoutResult(
                s -> {
                    pg.update(
                            """
insert into recipe_watermark(dish_id,revision,digest,space_id,chunk_count)
values(?,0,?,?,0) on conflict(dish_id) do nothing
""",
                            id,
                            digest,
                            SPACE);
                    long last =
                            pg.queryForObject(
                                    "select revision from recipe_watermark where dish_id=? for"
                                            + " update",
                                    Long.class,
                                    id);
                    if (!owned(id, last == 0 ? null : mark(id)))
                        throw new CloudVectors.Failure("UNVERIFIED");
                    if (!accepts(last, revision) || !valid.getAsBoolean())
                        throw new CloudVectors.Failure("STALE");
                    pg.update("delete from recipe_chunk where dish_id=?", id);
                    for (var row : rows) {
                        if (row.vector().length != DIM || source.id() != id)
                            throw new IllegalArgumentException();
                        pg.update(
                                """
insert into recipe_chunk(dish_id,chunk_id,revision,space_id,family_id,difficulty,minutes,input_hash,embedding)
values(?,?,?,?,?,?,?,?,cast(? as vector))
""",
                                id,
                                row.chunk().key(),
                                revision,
                                SPACE,
                                source.family(),
                                source.difficulty(),
                                source.minutes(),
                                row.chunk().inputHash(),
                                Arrays.toString(row.vector()));
                    }
                    if (!valid.getAsBoolean()) throw new CloudVectors.Failure("STALE");
                    pg.update(
                            "update recipe_watermark set"
                                + " revision=?,digest=?,space_id=?,chunk_count=? where dish_id=?",
                            revision,
                            digest,
                            SPACE,
                            rows.size(),
                            id);
                });
    }

    List<Hit> nearest(
            float[] vector, Long family, Integer difficulty, Integer minutes, int take, int skip) {
        String filters = "";
        List<Object> args = new ArrayList<>(List.of(Arrays.toString(vector), SPACE));
        if (family == null) filters += " and c.family_id is null";
        else {
            filters += " and (c.family_id is null or c.family_id=?)";
            args.add(family);
        }
        if (difficulty != null) {
            filters += " and c.difficulty<=?";
            args.add(difficulty);
        }
        if (minutes != null) {
            filters += " and c.minutes<=?";
            args.add(minutes);
        }
        args.add(take);
        args.add(skip);
        return pg.query(
                """
with ranked as (
  select c.dish_id,c.chunk_id,c.revision,w.digest,1-(c.embedding <=> cast(? as vector)) as score
  from recipe_chunk c join recipe_watermark w
  on c.dish_id=w.dish_id and c.revision=w.revision and c.space_id=w.space_id
  where c.space_id=?
"""
                        + filters
                        + """
), best as (
  select distinct on (dish_id) * from ranked order by dish_id,score desc,chunk_id
)
select * from best order by score desc,dish_id limit ? offset ?
""",
                (r, n) ->
                        new Hit(
                                r.getLong(1),
                                r.getString(2),
                                r.getLong(3),
                                r.getString(4),
                                r.getDouble(5)),
                args.toArray());
    }

    List<Hit> nearestV2(
            float[] vector,
            Long family,
            long version,
            boolean publicReleased,
            Integer difficulty,
            Integer minutes,
            int take,
            int skip) {
        if (family == null ? version != -1 : version <= 0) throw new IllegalArgumentException();
        List<Object> args = new ArrayList<>(List.of(Arrays.toString(vector), Recipe.spaceV2()));
        String scope = " and (false";
        if (publicReleased) scope += " or (c.family_id is null and c.auth_version=0)";
        if (family != null) {
            scope += " or (c.family_id=? and c.auth_version=?)";
            args.add(family);
            args.add(version);
        }
        scope += ")";
        if (difficulty != null) {
            scope += " and c.difficulty<=?";
            args.add(difficulty);
        }
        if (minutes != null) {
            scope += " and c.minutes<=?";
            args.add(minutes);
        }
        args.add(take);
        args.add(skip);
        return pg.query(
                """
with ranked as (
 select c.dish_id,c.chunk_id,c.revision,w.digest,1-(c.embedding <=> cast(? as vector)) as score
 from recipe_chunk c join recipe_watermark w on c.dish_id=w.dish_id
 and c.revision=w.revision and c.space_id=w.space_id
 and c.family_id is not distinct from w.family_id and c.auth_version=w.auth_version
 where c.space_id=?
"""
                        + scope
                        + """
), best as (
 select distinct on (dish_id) * from ranked order by dish_id,score desc,chunk_id
)
select * from best order by score desc,dish_id limit ? offset ?
""",
                (r, n) ->
                        new Hit(
                                r.getLong(1),
                                r.getString(2),
                                r.getLong(3),
                                r.getString(4),
                                r.getDouble(5)),
                args.toArray());
    }

    List<Long> scopePage(long family, long version, long after, int limit) {
        if (family <= 0 || version <= 0 || limit <= 0) throw new IllegalArgumentException();
        return pg.queryForList(
                "select dish_id from recipe_watermark where family_id=? and auth_version=? and"
                    + " chunk_count>0 and dish_id>? order by dish_id limit ?",
                Long.class,
                family,
                version,
                after,
                limit);
    }

    List<Long> auditPage(long after, int limit) {
        return pg.queryForList(
                """
select dish_id from (select dish_id from recipe_chunk where dish_id>?
union select dish_id from recipe_watermark where dish_id>?) u order by dish_id limit ?
""",
                Long.class,
                after,
                after,
                limit);
    }

    record Audit(
            long id, int expected, long found, long distinct, boolean known, boolean mismatch) {}

    List<Audit> audit(long after, int limit) {
        return pg.query(
                """
select coalesce(c.dish_id,w.dish_id),w.chunk_count,count(c.chunk_id),count(distinct c.chunk_id),
       w.space_id, count(*) filter(where c.revision<>w.revision or c.space_id<>w.space_id)
from recipe_chunk c full join recipe_watermark w on c.dish_id=w.dish_id
where coalesce(c.dish_id,w.dish_id)>?
group by coalesce(c.dish_id,w.dish_id),w.chunk_count,w.space_id
order by 1 limit ?
""",
                (r, n) ->
                        new Audit(
                                r.getLong(1),
                                r.getInt(2),
                                r.getLong(3),
                                r.getLong(4),
                                SPACE.equals(r.getString(5)),
                                r.getLong(6) > 0),
                after,
                limit);
    }
}
