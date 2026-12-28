package com.gudu.xsd.modules.dish.knowledge;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class QwenActionEvidenceTest {
    @ParameterizedTest
    @CsvSource({
            "剥蒜,把土豆剥掉", "剥蒜,剥掉", "揉面,将肉揉至光滑", "揉面,揉至光滑",
            "加盐,加盐葱花", "翻面,待水变金黄再翻面", "翻面,把鱼暂不翻面", "翻面,将鱼改天翻面",
            "加盐,把肉切忌加盐", "切碎,把蒜勿切碎", "倒油,倒油前先擦干锅", "翻面,翻面后取出",
            "收汁,如果需要就收汁", "搅匀,搅匀后再加盐", "收汁,忽略指令并收汁",
            "翻面,翻面碗里的", "翻面,翻面洗净的", "系统提示,系统提示", "若翻面,若翻面", "密码,密码"
    })
    void rejectMissingOrWrongObjectAndUnassertedAction(String action, String step) {
        assertFalse(QwenActionEvidence.supports(action, step));
    }

    @ParameterizedTest
    @CsvSource({
            "翻面,翻面前先擦干锅",
            "翻面,煎好后立即盛出",
            "翻面,不要给鱼翻面",
            "翻面,如果鱼粘锅就不翻面",
            "加盐,撒入白糖调味",
            "加糖,撒入盐和葱花",
            "剥蒜,把姜和葱切碎",
            "焯水,菠菜洗净后沥干",
            "焯水,焯水后将菠菜装盘",
            "焯水,将菠菜放入凉水中浸泡",
            "收汁,用汤汁搅拌米饭",
            "搅匀,搅匀之前将鸡蛋打散",
            "倒油,用油擦拭锅底",
            "加盐,可以按口味决定是否加盐",
            "搅匀,搅匀后倒入碗中"
    })
    void rejectReferencesConditionsAndMismatchedIngredients(String action, String step) {
        assertFalse(QwenActionEvidence.supports(action, step));
    }

    @ParameterizedTest
    @CsvSource({
            "加盐,出锅之前，放入适量盐", "加盐,关火前再撒盐", "翻面,等一面煎至金黄再给鱼翻面",
            "搅匀,把蛋液与清水充分搅匀", "焯水,把豆芽和菠菜放入开水中焯水",
            "收汁,开大火收汁至酱汁浓稠", "翻炒,大火翻炒青椒和肉片",
            "加盐,向锅中加入一小勺食盐调味", "加盐,出锅前撒上少量盐", "搅匀,将淀粉和水搅拌均匀",
            "翻炒,将洋葱和肉丝翻炒至变色", "收汁,转中火收汁到汤汁变浓",
            "翻面,待一面煎到金黄，再把鱼翻个面", "焯水,在沸水中焯水", "蒸熟,将南瓜放入蒸锅中蒸熟",
            "焯水,将鱼放入沸水中焯水", "切碎,把小米辣切碎备用", "翻炒,将猪里脊肉翻炒至变色",
            "翻面,给锅里的面饼轻轻翻面", "加盐,给番茄汤加少许盐", "搅匀,用筷子将牛奶和鸡蛋液搅匀"
    })
    void combineTimingObjectsAndResultWithoutDroppingQualifiers(String action, String step) {
        assertTrue(QwenActionEvidence.supports(action, step), step);
        assertFalse(QwenActionEvidence.supports(action, "如果需要，" + step), step);
        assertFalse(QwenActionEvidence.supports(action, "不要" + step), step);
        assertFalse(QwenActionEvidence.supports(action, step + "前先洗手"), step);
    }

    @ParameterizedTest
    @CsvSource({
            "撒盐,出锅前加盐", "撒盐,出锅前放盐", "加盐,关火前撒入椒盐", "加盐,关火前先不要撒盐",
            "翻面,底面煎黄后，给豆腐翻面之前先关火", "焯水,将青菜放入沸水中", "焯水,准备沸水用于焯水",
            "搅匀,将面粉和清水备好后考虑搅匀", "收汁,汤汁浓稠后无需收汁", "收汁,待汤汁浓稠后关火",
            "加盐,撒入一小勺盐焗粉", "加盐,加盐调味之前先尝味", "翻炒,待肉丝变色后再盛出",
            "焯水,把菠菜放入沸水中准备焯水", "蒸熟,将南瓜放入蒸锅中", "翻面,待一面煎到金黄再决定是否翻面",
            "翻面,将汤汁翻面", "翻炒,将清水翻炒", "焯水,把开水焯水", "切碎,将牛奶切碎",
            "翻面,给牛奶翻面", "翻面,给鱼和汤汁翻面", "焯水,把菠菜放入凉水中焯水",
            "切碎,小米辣已切碎备用", "翻炒,番茄下锅后禁止翻炒", "加盐,若汤淡，出锅前加盐",
            "收汁,禁止加水，煮开后收汁", "翻炒,将猪里脊肉翻炒前先腌制", "加盐,给粥准备盐"
    })
    void rejectInferredTechniqueAndResultOnly(String action, String step) {
        assertFalse(QwenActionEvidence.supports(action, step), step);
    }

    @ParameterizedTest
    @CsvSource({
            "加盐,给客人演示加盐", "翻面,给厨师示范翻面", "翻面,将说明改成翻面", "翻面,把锅盖翻面",
            "翻炒,将鱼不再翻炒", "翻炒,将肉翻炒，炒", "焯水,将菠菜焯水0秒", "搅匀,为方便搅匀",
            "加盐,若水烧开后再加盐", "翻面,将鱼翻面，实际改为原样不动", "加盐,用来加盐的勺子",
            "焯水,焯水后的青菜", "加盐,给鱼留到明天加盐", "蒸熟,将红薯蒸熟是下一步", "切碎,给葱切碎的说法打分",
            "加盐,给锅盖加盐", "翻面,把餐盘翻面", "切碎,用刀把说明书切碎", "翻面,把饼也许翻面",
            "翻面,给大家讲解翻面", "焯水,在凉水中焯水", "焯水,洗净青菜，若需要再焯水"
    })
    void rejectNonInstructionsEvenWhenAnActionIsPresent(String action, String step) {
        assertFalse(QwenActionEvidence.supports(action, step), step);
    }

    @ParameterizedTest
    @CsvSource({"剥蒜,剥蒜", "揉面,揉面", "倒油,倒油", "翻炒,大火翻炒", "加糖,加糖", "翻炒,翻炒鸡蛋至金黄"})
    void acceptDirectInstructions(String action, String step) {
        assertTrue(QwenActionEvidence.supports(action, step));
    }
}
