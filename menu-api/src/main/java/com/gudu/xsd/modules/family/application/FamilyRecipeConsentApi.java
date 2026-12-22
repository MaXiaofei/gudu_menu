package com.gudu.xsd.modules.family.application;

import com.gudu.xsd.common.BizException;
import com.gudu.xsd.modules.featureswitch.application.MiniRecipeGate;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;

@Service
public class FamilyRecipeConsentApi {
    public static final String NOTICE = "2026-12-v1";
    private final JdbcTemplate jdbc;
    private final SecureRandom random = new SecureRandom();

    @org.springframework.beans.factory.annotation.Autowired
    public FamilyRecipeConsentApi(
            @org.springframework.beans.factory.annotation.Qualifier("dataSource")
                    javax.sql.DataSource source) {
        this(new JdbcTemplate(source));
    }

    FamilyRecipeConsentApi(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record Cleanup(long familyId, long version) {}

    public record Notice(
            long familyId,
            boolean enabled,
            long version,
            String noticeVersion,
            LocalDateTime expiresAt,
            boolean canManage,
            String confirmation,
            String disclosure,
            int durationDays) {}

    private record State(long version, long owner, boolean enabled, LocalDateTime expires) {}

    private record Challenge(long version) {}

    public long activeVersion(long familyId) {
        List<Long> versions =
                jdbc.query(
                        """
SELECT c.version FROM family_recipe_consent c
JOIN family f ON f.id=c.family_id AND f.status='ACTIVE'
JOIN family_membership m ON m.family_id=f.id AND m.account_id=c.owner_id AND m.role='OWNER'
JOIN account a ON a.id=m.account_id AND a.status='ACTIVE' AND a.deleted_at IS NULL
WHERE c.family_id=? AND c.enabled=TRUE AND c.expires_at>CURRENT_TIMESTAMP AND c.notice_version='2026-12-v1'
""",
                        (rs, n) -> rs.getLong(1),
                        familyId);
        return versions.isEmpty() ? 0 : versions.get(0);
    }

    public void lock(long familyId) {
        if (jdbc.query(
                        "SELECT id FROM family WHERE id=? FOR UPDATE",
                        (rs, n) -> rs.getLong(1),
                        familyId)
                .isEmpty()) throw BizException.notFound("家庭不存在");
    }

    private boolean member(long family, long account, boolean owner) {
        Integer count =
                jdbc.queryForObject(
                        """
SELECT COUNT(*) FROM family_membership m JOIN family f ON f.id=m.family_id
JOIN account a ON a.id=m.account_id
WHERE m.family_id=? AND m.account_id=? AND f.status='ACTIVE' AND a.status='ACTIVE'
AND a.deleted_at IS NULL
"""
                                + (owner ? " AND m.role='OWNER'" : ""),
                        Integer.class,
                        family,
                        account);
        return count != null && count > 0;
    }

    private State state(long family) {
        List<State> rows =
                jdbc.query(
                        "SELECT version,owner_id,enabled,expires_at FROM family_recipe_consent"
                            + " WHERE family_id=?",
                        (rs, n) ->
                                new State(
                                        rs.getLong(1),
                                        rs.getLong(2),
                                        rs.getBoolean(3),
                                        rs.getTimestamp(4).toLocalDateTime()),
                        family);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private LocalDateTime now() {
        return jdbc.queryForObject("SELECT CURRENT_TIMESTAMP", Timestamp.class).toLocalDateTime();
    }

    @Transactional(rollbackFor = Exception.class)
    public Notice notice(long family, long account, String session) {
        lock(family);
        if (!member(family, account, false)) throw BizException.notFound("家庭不存在");
        boolean owner = member(family, account, true);
        State s = state(family);
        String token = null;
        if (owner && MiniRecipeGate.enabled(jdbc)) {
            byte[] bytes = new byte[32];
            random.nextBytes(bytes);
            token = HexFormat.of().formatHex(bytes);
            jdbc.update("DELETE FROM family_recipe_challenge WHERE expires_at<=CURRENT_TIMESTAMP");
            jdbc.update(
                    "INSERT INTO"
                        + " family_recipe_challenge(token_hash,session_hash,family_id,account_id,version,expires_at)"
                        + " VALUES(?,?,?,?,?,?)",
                    hash(token),
                    hash(session),
                    family,
                    account,
                    s == null ? 0 : s.version,
                    Timestamp.valueOf(now().plusMinutes(5)));
        }
        return new Notice(
                family,
                activeVersion(family) > 0,
                s == null ? 0 : s.version,
                NOTICE,
                s == null ? null : s.expires,
                owner,
                token,
                "北京区百炼用于菜谱语义检索。授权覆盖本户已有及后续有效菜谱，仅发送菜名、必要食材名称及别名、用量单位、步骤正文。可随时撤销，已发送内容无法撤回。",
                30);
    }

    @Transactional(rollbackFor = Exception.class)
    public void grant(
            long family, long account, String session, String token, String notice, int days) {
        lock(family);
        if (!member(family, account, true)) throw BizException.forbidden("仅主理人可确认");
        if (!MiniRecipeGate.enabled(jdbc)) throw BizException.forbidden("当前无法开启或续期授权");
        if (token == null || !NOTICE.equals(notice) || days != 30) throw new BizException("告知确认无效");
        List<Challenge> challenges =
                jdbc.query(
                        """
SELECT version FROM family_recipe_challenge WHERE token_hash=? AND session_hash=?
AND family_id=? AND account_id=? AND expires_at>CURRENT_TIMESTAMP
""",
                        (rs, n) -> new Challenge(rs.getLong(1)),
                        hash(token),
                        hash(session),
                        family,
                        account);
        if (challenges.isEmpty()) throw new BizException(BizException.CONFLICT, "确认已过期");
        long base = challenges.get(0).version;
        State s = state(family);
        long current = s == null ? 0 : s.version;
        if (current == base + 1
                && s != null
                && s.owner == account
                && activeVersion(family) == current) return;
        if (current != base) throw new BizException(BizException.CONFLICT, "授权版本已变化");
        if (s != null && s.enabled) invalidateState(family, account, "REPLACED");
        long version = Math.addExact(current, 1);
        Timestamp expiry = Timestamp.valueOf(now().plusDays(days));
        if (s == null)
            jdbc.update(
                    "INSERT INTO"
                        + " family_recipe_consent(family_id,version,owner_id,notice_version,enabled,expires_at)"
                        + " VALUES(?,?,?,?,TRUE,?)",
                    family,
                    version,
                    account,
                    NOTICE,
                    expiry);
        else
            jdbc.update(
                    "UPDATE family_recipe_consent SET"
                        + " version=?,owner_id=?,notice_version=?,enabled=TRUE,expires_at=? WHERE"
                        + " family_id=?",
                    version,
                    account,
                    NOTICE,
                    expiry,
                    family);
        // 只保留本次确认凭证用于幂等重试，其他并发确认已失效。
        jdbc.update(
                "DELETE FROM family_recipe_challenge WHERE family_id=? AND token_hash<>?",
                family,
                hash(token));
        audit(family, version, "GRANT", account);
    }

    @Transactional(rollbackFor = Exception.class)
    public void revoke(long family, long account, long version) {
        lock(family);
        if (!member(family, account, true)) throw BizException.forbidden("仅主理人可撤销");
        State s = state(family);
        if (s == null && version != 0 || s != null && s.version != version)
            throw new BizException(BizException.CONFLICT, "授权版本已变化");
        invalidate(family, account, "REVOKE");
    }

    /** 在家庭变更的业务事务内调用，调用方须先锁定家庭行。 */
    @Transactional(rollbackFor = Exception.class)
    public void invalidate(long family, long actor, String reason) {
        jdbc.update("DELETE FROM family_recipe_challenge WHERE family_id=?", family);
        invalidateState(family, actor, reason);
    }

    private void invalidateState(long family, long actor, String reason) {
        State s = state(family);
        if (s == null || !s.enabled) return;
        jdbc.update("UPDATE family_recipe_consent SET enabled=FALSE WHERE family_id=?", family);
        jdbc.update(
                "INSERT INTO family_recipe_cleanup(family_id,version,done) SELECT ?,?,FALSE WHERE"
                    + " NOT EXISTS (SELECT 1 FROM family_recipe_cleanup WHERE family_id=? AND"
                    + " version=?)",
                family,
                s.version,
                family,
                s.version);
        audit(family, s.version, reason, actor);
    }

    private void audit(long family, long version, String action, long actor) {
        jdbc.update(
                "INSERT INTO family_recipe_consent_audit(family_id,version,action,actor_id)"
                    + " VALUES(?,?,?,?)",
                family,
                version,
                action,
                actor);
    }

    public List<Cleanup> pendingCleanup(int limit) {
        // 到期立即由 activeVersion 拒绝，巡检持久化清理意图。
        List<Long> expired =
                jdbc.query(
                        """
SELECT c.family_id FROM family_recipe_consent c WHERE c.enabled=TRUE AND
(c.expires_at<=CURRENT_TIMESTAMP OR c.notice_version<>'2026-12-v1' OR NOT EXISTS (
  SELECT 1 FROM family f JOIN family_membership m ON m.family_id=f.id
  JOIN account a ON a.id=m.account_id
  WHERE f.id=c.family_id AND f.status='ACTIVE' AND m.account_id=c.owner_id
  AND m.role='OWNER' AND a.status='ACTIVE' AND a.deleted_at IS NULL))
ORDER BY c.family_id LIMIT ?
""",
                        (rs, n) -> rs.getLong(1),
                        Math.max(1, Math.min(limit, 1000)));
        var transactions =
                new org.springframework.transaction.support.TransactionTemplate(
                        new org.springframework.jdbc.datasource.DataSourceTransactionManager(
                                java.util.Objects.requireNonNull(jdbc.getDataSource())));
        for (long family : expired) {
            try {
                transactions.executeWithoutResult(
                        tx -> {
                            lock(family);
                            State s = state(family);
                            if (s != null && s.enabled && activeVersion(family) == 0)
                                invalidate(family, s.owner, "EXPIRED_OR_INVALID");
                        });
            } catch (org.springframework.dao.DataAccessException ex) {
                org.slf4j.LoggerFactory.getLogger(FamilyRecipeConsentApi.class)
                        .warn("家庭授权失效登记失败 familyId={}", family);
            }
        }
        return jdbc.query(
                "SELECT family_id,version FROM family_recipe_cleanup WHERE done=FALSE ORDER BY"
                    + " family_id,version LIMIT ?",
                (rs, n) -> new Cleanup(rs.getLong(1), rs.getLong(2)),
                Math.max(0, Math.min(limit, 1000)));
    }

    public void cleaned(long family, long version) {
        jdbc.update(
                "UPDATE family_recipe_cleanup SET done=TRUE WHERE family_id=? AND version=?",
                family,
                version);
    }

    private static String hash(String value) {
        if (value == null || value.isBlank()) throw new BizException("缺少会话");
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
