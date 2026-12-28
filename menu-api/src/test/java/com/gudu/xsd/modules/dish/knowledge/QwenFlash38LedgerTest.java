package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.*;
import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

class QwenFlash38LedgerTest {
    private final KnowledgeFixture f=new KnowledgeFixture();
    private final String run=UUID.randomUUID().toString();
    private final String hash="1".repeat(64);

    @BeforeEach void prepare() {
        f.options.isolated=true;
        f.db.sql.update("insert into recipe_cloud_grant values('ANSWER_EVAL',0,?)",Long.MAX_VALUE);
        new ResourceDatabasePopulator(new FileSystemResource("sql/V106__recipe_answer_attempt.sql")).execute(f.ds);
    }

    private RecipeAnswerLedger ledger(QwenGeneration model) {
        return new RecipeAnswerLedger(f.db,f.budget,f.clock,model);
    }

    @Test void maximumBillAndRestartUnderOldSettings() {
        var current=ledger(QwenGeneration.FLASH_38);
        var old=ledger(QwenGeneration.FLASH_37);
        var t=current.reserve(run,"SEMANTIC","M01",1,hash);
        assertNotNull(t);
        assertEquals(1078400,f.sum("reserved"));
        assertEquals("cn-beijing/qwen3.8-flash",f.db.sql.queryForObject(
                "select space_id from recipe_charge where attempt=?",String.class,t.id()));
        assertEquals(800L,f.db.sql.queryForObject("select rate_nano from recipe_charge where attempt=?",Long.class,t.id()));
        assertEquals(2700L,f.db.sql.queryForObject(
                "select output_nano_per_token from recipe_answer_attempt where attempt=?",Long.class,t.id()));
        assertFalse(old.begin(t));
        assertTrue(current.begin(t));
        assertTrue(old.settle(t,1024,96));
        assertFalse(current.settle(t,1024,96));
        assertEquals(1078400,f.sum("spent"));
        assertEquals(0,f.sum("reserved"));
        assertNull(old.reserve(run,"SEMANTIC","M02",1,hash));
    }

    @Test void historicalAttemptKeepsItsOwnPrice() {
        var old=ledger(QwenGeneration.FLASH_37);
        var t=old.reserve(run,"HOLDOUT","H01",1,hash);
        assertTrue(old.begin(t));
        assertTrue(ledger(QwenGeneration.FLASH_38).settle(t,200,20));
        assertEquals(56000,f.sum("spent"));
        assertEquals(0,f.sum("reserved"));
    }

    @Test void exactBudgetCanBeReleasedBeforeSending() {
        var l=ledger(QwenGeneration.FLASH_38);
        f.options.monthly=BigDecimal.valueOf(1078399,9);
        assertNull(l.reserve(run,"SEMANTIC","M01",1,hash));
        f.options.monthly=BigDecimal.valueOf(1078400,9);
        var t=l.reserve(run,"SEMANTIC","M01",1,hash);
        assertNotNull(t);
        assertFalse(l.begin(t,false));
        assertEquals(0,f.sum("reserved"));
        assertEquals(0,f.sum("spent"));
    }

    @Test void fullBatchCannotSpendBeyondItsCap() {
        var l=ledger(QwenGeneration.FLASH_38);
        for (int i=1;i<=28;i++) {
            var t=l.reserve(run,i<=20?"SEMANTIC":"HOLDOUT",
                    i<=20?String.format(java.util.Locale.ROOT,"M%02d",i):"H0"+(i-20),1,hash);
            assertTrue(l.begin(t));
            assertTrue(l.settle(t,1024,96));
        }
        assertEquals(30195200,f.sum("spent"));
        assertEquals(0,f.sum("reserved"));
        assertNull(l.reserve(run,"SEMANTIC","M21",1,hash));
    }

    @ParameterizedTest
    @ValueSource(strings={"recipe_charge set space_id='cn-beijing/qwen3.7-flash'",
            "recipe_charge set reserved=281600","recipe_charge set rate_nano=200",
            "recipe_answer_attempt set input_nano_per_token=200","recipe_answer_attempt set output_nano_per_token=800"})
    void changedChargeFailsClosed(String update) {
        var l=ledger(QwenGeneration.FLASH_38);
        var t=l.reserve(run,"SEMANTIC","M01",1,hash);
        assertTrue(l.begin(t));
        f.db.sql.update("update "+update+" where attempt=?",t.id());
        assertFalse(l.settle(t,200,20));
        assertEquals(1078400,f.sum("reserved"));
        assertEquals(0,f.sum("spent"));
        assertNull(l.reserve(run,"SEMANTIC","M02",1,hash));
    }
}
