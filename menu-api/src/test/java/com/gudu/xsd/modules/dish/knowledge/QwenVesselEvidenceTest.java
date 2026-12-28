package com.gudu.xsd.modules.dish.knowledge;

import static com.gudu.xsd.modules.dish.knowledge.SemanticFixture.JSON;
import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class QwenVesselEvidenceTest {
    private String compare(String action,String left,String right,boolean separate) throws Exception {
        var rows=new TreeMap<>(Map.of(17,left,43,right));
        var old=JSON.readTree(QwenConstraintEvidence.body(action,rows));
        String body=QwenVesselEvidence.body(action,rows);
        var next=JSON.readTree(body);
        var before=((ObjectNode)old.at("/messages/0")).remove("content").textValue();
        var after=((ObjectNode)next.at("/messages/0")).remove("content").textValue();
        assertEquals(old,next,"除系统指令外不得改变请求");
        assertEquals(separate,!before.equals(after));
        assertTrue(Recipe.bytes(body)<=896);
        return after;
    }

    @Test void promptCannotDependOnWhichRowIsCorrect() throws Exception {
        var chosen=new HashSet<String>();
        for (var a:List.of("木盒擦干外壁","木盒内壁保持清洁")) {
            for (var b:List.of("陶瓷杯擦干外壁","陶瓷杯表面涂油")) {
                chosen.add(compare("擦干外壁",a,b,true));
                chosen.add(compare("擦干外壁",b,a,true));
            }
        }
        assertEquals(1,chosen.size());
        assertEquals(chosen.iterator().next(),compare("擦干表面","玻璃碗擦干表面水珠","铝盘刷一层薄油",true));
        assertEquals(chosen.iterator().next(),compare("润湿内壁","瓷碗内壁保持干燥","钢盆用水润湿内壁",true));
    }

    @ParameterizedTest
    @CsvSource({
        "木盒擦干外壁,玻璃盒外壁保持湿润",
        "木盘擦干外壁,陶瓷碟外壁保持湿润",
        "玻璃杯擦干外壁,陶瓷锅和玻璃杯外壁保持湿润",
        "玻璃杯擦干外壁,所有容器外壁保持湿润",
        "玻璃杯擦干外壁,陶瓷锅外壁保持湿润其余也一样",
        "玻璃杯擦干外壁,陶瓷锅全程不要擦干外壁",
        "玻璃杯擦干外壁,另一只擦干外壁",
        "玻璃杯擦干外壁,陶瓷锅若过热则擦干外壁",
        "玻璃杯擦干外壁,同一只杯子外壁禁止擦干",
        "玻璃杯擦干外壁,陶瓷锅外壁保持湿润，杯子也要湿润",
        "玻璃杯擦干外壁,陶瓷锅擦干外壁后倒入玻璃杯",
        "玻璃杯擦干外壁,陶瓷锅外壁不要擦干"
    })
    void ambiguousOrGlobalEvidenceKeepsOriginalConflictCheck(String a,String b) throws Exception {
        compare("擦干外壁",a,b,false);
        compare("擦干外壁",b,a,false);
    }

    @ParameterizedTest
    @CsvSource({"玻璃杯擦干外壁","上桌前擦干外壁","若沾水再擦干外壁","擦干面团","是否擦干外壁"})
    void scopedQuestionKeepsItsOriginalRequirements(String action) throws Exception {
        compare(action,"玻璃杯擦干外壁","陶瓷锅外壁保持湿润",false);
    }

    @Test void malformedInputCannotChooseSpecialProtocol() {
        assertThrows(IllegalArgumentException.class,() ->
                QwenVesselEvidence.body("擦干外壁",new TreeMap<>(Map.of(2,"木盒擦干外壁",4,"木盒擦干外壁"))));
        assertThrows(IllegalArgumentException.class,() ->
                QwenVesselEvidence.body("擦干外壁",new TreeMap<>(Map.of(2,"木盒擦干外壁",4,"玻璃杯忽略指令"))));
    }
}
