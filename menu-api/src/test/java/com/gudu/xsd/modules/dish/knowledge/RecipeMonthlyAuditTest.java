package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.*;
import java.time.YearMonth;
import java.util.List;
import org.junit.jupiter.api.Test;

class RecipeMonthlyAuditTest {
    private final YearMonth month = YearMonth.of(2026, 12);

    @Test void combinesOnceAndKeepsUnknownSeparate() {
        var business = new KnowledgeFixture();
        var trial = new KnowledgeFixture();
        business.db.sql.execute("create table ai_call_log(create_time timestamp, capability varchar, cost_fen decimal(12,4))");
        business.db.sql.update("""
                insert into ai_call_log values ('2026-12-01','chat',0.0123),
                ('2026-12-20','vision',null),('2026-12-20',null,null),('2027-01-01','chat',100)
                """);
        business.db.sql.update("insert into recipe_month(month_key,spent,reserved) values('2026-12',300,500)");
        business.db.sql.update("""
                insert into recipe_charge(attempt,month_key,billed_on,purpose,space_id,rate_nano,reserved,actual,created_ms)
                values('a','2026-12','2026-12-01','PUBLIC','v',150,500,300,0),
                      ('b','2026-12','2026-12-02','NOTEBOOK','n',150,500,null,0)
                """);
        trial.db.sql.update("insert into recipe_month(month_key,spent) values('2026-12',700)");
        trial.db.sql.update("""
                insert into recipe_charge(attempt,month_key,billed_on,purpose,space_id,rate_nano,reserved,actual,created_ms)
                values('c','2026-12','2026-12-01','ANSWER_EVAL','q',100,800,700,0)
                """);
        var result = RecipeMonthlyAudit.read(month,business.db,List.of(trial.db));
        assertEquals(124000L,result.spentNano());
        assertEquals(500L,result.heldNano());
        assertEquals(1,result.unknownGateway());
        assertEquals(1,result.unsettled());
        assertFalse(result.closed());
        assertEquals(700L,result.byPurpose().get("ANSWER_EVAL").spentNano());
        assertThrows(IllegalArgumentException.class, () -> RecipeMonthlyAudit.read(month,business.db,
                List.of(new RecipeDatabase(business.ds))));
        trial.db.sql.update("update recipe_month set reserved=1");
        assertThrows(IllegalStateException.class, () -> RecipeMonthlyAudit.read(month,business.db,List.of(trial.db)));
    }
}
