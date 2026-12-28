package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class RecipeActionClausesTest {
    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            加盐 | 撒入少量食盐，轻轻拌匀后尝味 | true
            加盐 | 撒入少量食盐，轻轻拌匀后取消 | false
            翻面 | 把鱼排翻到另一面，煎至表面金黄 | true
            翻面 | 把锅盖转到另一侧继续煎 | false
            翻面 | 把肉片转到另一侧 | false
            搅匀 | 用筷子把鸡蛋打匀，倒入平底锅中摊开 | true
            搅匀 | 用筷子把鸡蛋打匀，倒入平底锅中摊开之前停止 | false
            加盐 | 撒入少量食盐，拌匀再尝一下咸淡 | true
            加盐 | 撒入少量食盐，拌匀再 | false
            加盐 | 撒入少量食盐，拌匀再决定是否加盐 | false
            加盐 | 撒入少量食盐，拌匀后丢掉再尝味 | false
            翻面 | 鱼排煎至边缘变色时翻面，再煎另一边 | true
            翻面 | 把锅盖翻面，再煎另一面 | false
            焯水 | 青菜焯水，捞出后过冷水 | true
            焯水 | 青菜焯水，捞出后过冷水再 | false
            搅匀 | 把面糊搅匀，直到没有干粉团 | true
            加盐 | 锅里加盐，倒入碗中，若太咸则冲洗 | false
            翻面 | 把鱼翻面，继续煮至汤汁变少 | false
            切碎 | 将葱切碎，留作点缀，改为整根使用 | false
            切碎 | 将葱切碎，留作点缀，备用 | true
            切碎 | 把香菜切碎，留作最后点缀 | true
            加盐 | 汤煮开后，往锅里加盐调味 | true
            翻炒 | 青椒下锅后，大火翻炒至断生 | true
            收汁 | 开大火收汁，继续煮至汤汁变少 | true
            翻面 | 饼底煎黄后翻面，再把另一面煎熟 | true
            搅匀 | 加入清水后搅匀，直到碗里没有结块 | true
            焯水 | 菠菜放入沸水中焯水半分钟，捞出沥干 | true
            加盐 | 往锅里加糖调味，盐留到最后再决定 | false
            翻炒 | 青椒下锅后盖盖焖熟，全程不翻动 | false
            收汁 | 汤汁变少时立刻添水，保持清汤状态 | false
            翻面 | 豆腐底面煎黄后继续煎这一面，不要翻动 | false
            切碎 | 把香菜切碎，留作点缀并准备其他配料 | false
            收汁 | 开大火收汁，继续煮到锅中汤汁变少 | true
            搅匀 | 加入清水后搅匀，直到碗里没有结块，避免结块 | false
            翻面 | 饼底煎黄后翻面，盛出后倒入锅中 | false
            """)
    void checksExplicitClauseContext(String action, String step, boolean expected) {
        assertEquals(expected, QwenActionEvidence.supports(action, step));
    }
}
