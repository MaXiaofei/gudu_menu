package com.gudu.xsd.modules.family.application;

import static org.junit.jupiter.api.Assertions.*;

import com.gudu.xsd.common.BizException;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

class FamilyRecipeConsentApiTest {
    JdbcTemplate db;
    FamilyRecipeConsentApi api;

    @BeforeEach
    void setup() throws Exception {
        db =
                new JdbcTemplate(
                        new DriverManagerDataSource(
                                "jdbc:h2:mem:"
                                        + UUID.randomUUID()
                                        + ";MODE=MySQL;DB_CLOSE_DELAY=-1",
                                "sa",
                                ""));
        db.execute("CREATE TABLE family(id BIGINT PRIMARY KEY,status VARCHAR(20))");
        db.execute(
                "CREATE TABLE account(id BIGINT PRIMARY KEY,status VARCHAR(20),deleted_at"
                    + " DATETIME)");
        db.execute(
                "CREATE TABLE family_membership(family_id BIGINT,account_id BIGINT,role"
                    + " VARCHAR(20))");
        for (String sql :
                Files.readString(Path.of("sql/V103__family_recipe_consent.sql")).split(";")) {
            if (!sql.isBlank()) db.execute(sql);
        }
        db.execute("INSERT INTO family VALUES(1,'ACTIVE'),(2,'ACTIVE')");
        db.execute(
                "INSERT INTO account"
                    + " VALUES(10,'ACTIVE',NULL),(11,'ACTIVE',NULL),(12,'DEACTIVATED',NULL)");
        db.execute(
                "INSERT INTO family_membership VALUES(1,10,'OWNER'),(1,11,'ADMIN'),(2,11,'OWNER')");
        db.execute("create table sys_switch(switch_key varchar(100) primary key,enabled int)");
        db.update("insert into sys_switch values('agent.chat.enabled.mp',1)");
        api = new FamilyRecipeConsentApi(db);
    }

    @Test
    void masterAndAssistantBlockGrantButNotWithdrawal() {
        var n = api.notice(1, 10, "s");
        api.grant(1, 10, "s", n.confirmation(), n.noticeVersion(), n.durationDays());
        var renew = api.notice(1, 10, "s");
        db.update("insert into sys_switch values('ai.master.enabled.mp',0)");
        var closed = api.notice(1, 10, "s");
        assertEquals(1L, closed.familyId());
        assertTrue(closed.enabled());
        assertTrue(closed.canManage());
        assertNull(closed.confirmation());
        assertThrows(BizException.class, () -> api.grant(1, 10, "s", renew.confirmation(),
                renew.noticeVersion(), renew.durationDays()));
        api.revoke(1, 10, closed.version());
        db.update("update sys_switch set enabled=1 where switch_key='ai.master.enabled.mp'");
        assertEquals(0, api.activeVersion(1));
        assertThrows(BizException.class, () -> api.grant(1, 10, "s", renew.confirmation(),
                renew.noticeVersion(), renew.durationDays()));
        db.update("update sys_switch set enabled=0 where switch_key='agent.chat.enabled.mp'");
        assertNull(api.notice(1,10,"s").confirmation());
    }

    @Test
    void consentIsBoundToOwnerSessionAndVersion() {
        assertEquals(0, api.activeVersion(1));
        var notice = api.notice(1, 10, "session");
        assertThrows(
                BizException.class,
                () ->
                        api.grant(
                                1,
                                11,
                                "session",
                                notice.confirmation(),
                                notice.noticeVersion(),
                                30));
        assertThrows(
                BizException.class,
                () -> api.grant(1, 10, "other", notice.confirmation(), notice.noticeVersion(), 30));
        api.grant(1, 10, "session", notice.confirmation(), notice.noticeVersion(), 30);
        api.grant(1, 10, "session", notice.confirmation(), notice.noticeVersion(), 30);
        assertEquals(1, api.activeVersion(1));
        assertEquals(0, api.activeVersion(2));
        api.revoke(1, 10, 1);
        api.revoke(1, 10, 1);
        assertEquals(0, api.activeVersion(1));
        var next = api.notice(1, 10, "session");
        api.grant(1, 10, "session", next.confirmation(), next.noticeVersion(), 30);
        assertEquals(2, api.activeVersion(1));
        assertThrows(BizException.class, () -> api.revoke(1, 10, 1));
        assertEquals(new FamilyRecipeConsentApi.Cleanup(1, 1), api.pendingCleanup(10).get(0));
        api.cleaned(1, 1);
        assertTrue(api.pendingCleanup(10).isEmpty());
    }

    @Test
    void withdrawalInvalidatesOutstandingRenewalAndTransferInvalidatesEvenWithoutConsent() {
        var initial = api.notice(1, 10, "session");
        api.grant(1, 10, "session", initial.confirmation(), initial.noticeVersion(), 30);
        var renewal = api.notice(1, 10, "session");
        api.revoke(1, 10, 1);
        assertThrows(
                BizException.class,
                () ->
                        api.grant(
                                1,
                                10,
                                "session",
                                renewal.confirmation(),
                                renewal.noticeVersion(),
                                30));
        var after = api.notice(1, 10, "session");
        api.invalidate(1, 10, "FAMILY_CHANGED");
        assertThrows(
                BizException.class,
                () -> api.grant(1, 10, "session", after.confirmation(), after.noticeVersion(), 30));
        assertEquals(0, api.activeVersion(1));
    }

    @Test
    void withdrawalCancelsPendingConfirmationEvenWhenAlreadyDisabled() {
        var first = api.notice(1, 10, "session");
        api.revoke(1, 10, 0);
        assertThrows(
                BizException.class,
                () -> api.grant(1, 10, "session", first.confirmation(), first.noticeVersion(), 30));
        var fresh = api.notice(1, 10, "session");
        api.grant(1, 10, "session", fresh.confirmation(), fresh.noticeVersion(), 30);
        api.revoke(1, 10, 1);
        var disabled = api.notice(1, 10, "session");
        assertThrows(BizException.class, () -> api.revoke(1, 10, 0));
        api.revoke(1, 10, 1);
        assertThrows(
                BizException.class,
                () ->
                        api.grant(
                                1,
                                10,
                                "session",
                                disabled.confirmation(),
                                disabled.noticeVersion(),
                                30));
        assertEquals(0, api.activeVersion(1));
    }

    @Test
    void renewalIsIdempotentAndCannotReplayAfterWithdrawal() {
        var initial = api.notice(1, 10, "session");
        api.grant(1, 10, "session", initial.confirmation(), initial.noticeVersion(), 30);
        var renewal = api.notice(1, 10, "session");
        var competing = api.notice(1, 10, "session");
        api.grant(1, 10, "session", renewal.confirmation(), renewal.noticeVersion(), 30);
        api.grant(1, 10, "session", renewal.confirmation(), renewal.noticeVersion(), 30);
        assertEquals(2, api.activeVersion(1));
        assertThrows(
                BizException.class,
                () ->
                        api.grant(
                                1,
                                10,
                                "session",
                                competing.confirmation(),
                                competing.noticeVersion(),
                                30));
        assertEquals(1, api.pendingCleanup(10).size());
        assertThrows(
                BizException.class,
                () ->
                        api.grant(
                                1,
                                10,
                                "session",
                                initial.confirmation(),
                                initial.noticeVersion(),
                                30));
        api.revoke(1, 10, 2);
        for (var old : java.util.List.of(initial, renewal, competing)) {
            assertThrows(
                    BizException.class,
                    () -> api.grant(1, 10, "session", old.confirmation(), old.noticeVersion(), 30));
        }
        assertEquals(0, api.activeVersion(1));
        assertEquals(2, api.pendingCleanup(10).size());
    }

    @Test
    void disabledAccountAndUnknownNoticeAreRejected() {
        var notice = api.notice(1, 10, "session");
        api.grant(1, 10, "session", notice.confirmation(), notice.noticeVersion(), 30);
        db.update("UPDATE family_recipe_consent SET notice_version='old' WHERE family_id=1");
        assertEquals(0, api.activeVersion(1));
        db.update(
                "UPDATE family_recipe_consent SET notice_version=? WHERE family_id=1",
                FamilyRecipeConsentApi.NOTICE);
        db.update("UPDATE account SET status='DEACTIVATED' WHERE id=10");
        assertEquals(0, api.activeVersion(1));
        assertThrows(BizException.class, () -> api.notice(1, 10, "session"));
    }

    @Test
    void expiryAndOwnerChangeFailClosed() {
        var notice = api.notice(1, 10, "session");
        api.grant(1, 10, "session", notice.confirmation(), notice.noticeVersion(), 30);
        db.update("UPDATE family_membership SET role='MEMBER' WHERE family_id=1 AND account_id=10");
        assertEquals(0, api.activeVersion(1));
        assertEquals(1, api.pendingCleanup(10).size());
        db.update("UPDATE family_membership SET role='OWNER' WHERE family_id=1 AND account_id=10");
        assertEquals(0, api.activeVersion(1));
        var next = api.notice(1, 10, "session");
        api.grant(1, 10, "session", next.confirmation(), next.noticeVersion(), 30);
        db.update(
                "UPDATE family_recipe_consent SET expires_at=CURRENT_TIMESTAMP WHERE family_id=1");
        assertEquals(0, api.activeVersion(1));
        assertEquals(2, api.pendingCleanup(10).size());
    }
}
