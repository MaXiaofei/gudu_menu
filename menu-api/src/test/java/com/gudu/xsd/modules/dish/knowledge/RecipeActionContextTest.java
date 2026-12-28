package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class RecipeActionContextTest {
    @ParameterizedTest(name = "{0} / {1} → {2}")
    @CsvSource(delimiter = '|', textBlock = """
            搅匀 | 轻轻搅匀，直到碗中没有结块 | true
            搅匀 | 不要搅匀，直到碗中没有结块 | false
            搅匀 | 把鸡蛋打散，直到没有颗粒 | false
            搅匀 | 如果需要就搅匀，直到没有结块 | false
            搅匀 | 先拌匀，后来改为不用搅匀 | false
            翻面 | 土豆饼一面煎黄后，用夹子将它翻面 | true
            翻面 | 锅盖一面煎黄后，用夹子将它翻面 | false
            翻面 | 把它翻面 | false
            翻面 | 豆腐和鱼一面煎黄后，把它翻面 | false
            翻炒 | 土豆丝下锅后用铲子拨炒至断生 | true
            翻炒 | 土豆丝下锅后用铲子拨开 | false
            蒸熟 | 盖上锅盖，把鸡肉隔水蒸至肉质熟透 | true
            蒸熟 | 盖上锅盖，把鸡肉隔水蒸至肉质变白 | false
            蒸熟 | 把鱼放入蒸笼，蒸熟后取出 | true
            蒸熟 | 蒸熟后取出 | false
            蒸熟 | 把盘子放入蒸笼，蒸熟后取出 | false
            蒸熟 | 把鱼放入蒸笼，若已蒸熟后取出 | false
            收汁 | 汤汁变浓后盛出 | false
            收汁 | 转中火收汁，煮至锅里的酱汁略微浓稠 | true
            加盐 | 给锅里的锅盖加盐，搅拌几下即可 | false
            翻面 | 把鱼排翻面，煎两分钟左右 | true
            翻面 | 把鱼排翻面，煎两分钟左右，实际保持原样 | false
            搅匀 | 让面糊静置，直到看不见颗粒 | false
            焯水 | 把菜心下凉水焯水，随后捞出 | false
            加盐 | 不要加盐 | false
            加盐 | 不要急着下锅，也不要加盐 | false
            翻炒 | 先别翻炒，等肉片变色 | false
            翻面 | 饼底未定型时不要翻面 | false
            蒸熟 | 鱼肉还没有蒸熟 | false
            切碎 | 切碎的葱备用 | false
            搅匀 | 为了搅匀蛋液，准备一双筷子 | false
            收汁 | 想要收汁，先准备一口锅 | false
            焯水 | 焯水之前准备一盆凉水 | false
            翻炒 | 翻炒后留下的汤汁倒掉 | false
            加盐 | 盐已经融化，汤味鲜咸 | false
            翻面 | 两面都呈金黄色 | false
            切碎 | 将香菜切成段 | false
            搅匀 | 把鸡蛋打散备用 | false
            加盐 | 加糖调味 | false
            翻面 | 将汤汁翻面 | false
            收汁 | 汤汁已经浓稠 | false
            蒸熟 | 蒸锅里水开后关火 | false
            加盐 | 先加盐，随即改为不加盐 | false
            翻炒 | 先翻炒，实际无需翻炒 | false
            切碎 | 把蒜瓣剁成细末 | true
            翻面 | 用铲子将煎蛋翻过来 | true
            搅匀 | 轻轻搅拌到均匀 | true
            加盐 | 汤开后撒少许食盐，再搅匀 | true
            焯水 | 将菜心放入沸水中烫半分钟，捞出 | true
            收汁 | 将酱汁煮至浓稠 | true
            收汁 | 把粥煮到浓稠 | false
            翻面 | 将锅盖翻过来 | false
            翻面 | 将酸奶翻过来 | false
            蒸熟 | 上锅蒸十分钟 | false
            切碎 | 切成细末后再下锅 | false
            搅匀 | 搅到糖完全溶化 | false
            焯水 | 放进开水里煮两分钟再捞出 | false
            加盐 | 肉片下锅，加入少许盐 | true
            翻炒 | 锅热后下入肉片，翻炒至变色 | true
            翻面 | 饼底定型后，给面饼翻面 | true
            切碎 | 洗净香菜，再切碎 | true
            搅匀 | 加入清水，把蛋液搅匀 | true
            焯水 | 水烧开后，将青菜焯水 | true
            加盐 | 把青菜放进盐里 | false
            焯水 | 将青菜放入沸水里烫二十分钟，再捞出 | false
            翻炒 | 用铲子拨动豆芽 | false
            搅匀 | 打至蛋液颜色一致 | false
            蒸熟 | 隔水蒸十分钟后检查熟度 | false
            翻面 | 煎两分钟后把锅盖翻面 | false
            翻面 | 用锅铲拨动面饼 | false
            翻面 | 用锅铲拨动锅盖 | false
            翻面 | 面饼翻了个面 | true
            翻面 | 面饼两面都变成金黄色 | false
            收汁 | 把汤汁煮到变少 | true
            收汁 | 把汤汁煮到变少后加水 | false
            收汁 | 把肉片煮到变少 | false
            加盐 | 把一撮食盐撒进锅里 | true
            加盐 | 食盐不要撒上 | false
            加盐 | 先把肉片煮两分钟后，再撒盐 | true
            加盐 | 先把肉片煮两分钟后，再不要撒盐 | false
            蒸熟 | 将鱼肉隔水蒸至熟透 | true
            蒸熟 | 将鱼肉隔水蒸至熟透前取出 | false
            切碎 | 把香菜剁碎 | true
            切碎 | 把锅铲剁碎 | false
            焯水 | 将青菜放入沸水里烫半分钟，再捞出 | true
            焯水 | 将青菜放入凉水短烫后捞出 | false
            """)
    void verifiesActionInContext(String action, String raw, boolean expected) {
        assertEquals(expected, QwenActionEvidence.supports(action, raw));
    }
}
