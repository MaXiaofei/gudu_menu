package com.gudu.xsd.modules.dish.knowledge;

import java.util.regex.Pattern;

/** 只判断原文的作用范围。名称不完整、复合要求、全局限制或同类器具均不作分离。 */
final class QwenVesselScope {
    private QwenVesselScope() {}

    private static final Pattern TOOL=Pattern.compile(
            "^(?:玻璃|陶瓷|不锈钢|硅胶|塑料|搪瓷|陶|瓷|木|竹|铜|钢|铝|铁)(碗|盘|碟|盆|杯|锅|盅|罐|瓶|盒)(.+)$");
    private static final String PART="(?:内壁|外壁|表面|底部|外层|内侧|边缘|四周)";
    private static final String SURFACE_ACTION="(?:润湿|刷洗|擦干|抹平|清洁|擦净|打湿|清洗)"+PART;
    private static final Pattern SURFACE=Pattern.compile("^"+SURFACE_ACTION+"$");
    private static final Pattern LOCAL=Pattern.compile("^(?:"+PART+"保持(?:干燥|湿润|清洁)|"
            +"(?:"+PART+")?(?:刷|抹|涂)(?:一层|少许)?(?:油|薄油|黄油|食用油))$");
    private static final Pattern OPERATION=Pattern.compile(
            "^(?:用水|用清水)?"+SURFACE_ACTION+"(?:水珠|水分)?$");

    // 请求构建只检查两句是否各自局限于独立的器具，不比较问题与某一句的动词。
    static boolean independent(String action,String first,String second) {
        if (!SURFACE.matcher(action).matches()) return false;
        String left=localKind(first), right=localKind(second);
        return left!=null && right!=null && !left.equals(right);
    }

    private static String localKind(String step) {
        var match=TOOL.matcher(step);
        if (!match.matches()) return null;
        var rest=match.group(2);
        return OPERATION.matcher(rest).matches() || LOCAL.matcher(rest).matches()
                ?kind(match.group(1)):null;
    }

    // 仅完整匹配两条局部器具指令时才区分作用对象。未知修饰、全局要求或指代均不豁免。
    static boolean separate(String action,String positive,String opposing) {
        if (!SURFACE.matcher(action).matches()) return false;
        var a=TOOL.matcher(positive);
        var b=TOOL.matcher(opposing);
        if (!a.matches() || !b.matches() || kind(a.group(1)).equals(kind(b.group(1)))) return false;
        return a.group(2).matches("(?:用水|用清水)?"+Pattern.quote(action)+"(?:水珠|水分)?")
                && LOCAL.matcher(b.group(2)).matches();
    }

    // 只接受器具名后直接接时间锚点的两句，避免将复合对象或指代误作不同器具。
    static boolean differentTimedTools(String a,String b,String anchor) {
        var left=TOOL.matcher(a);
        var right=TOOL.matcher(b);
        return left.matches() && right.matches() && left.group(2).startsWith(anchor)
                && right.group(2).startsWith(anchor) && !kind(left.group(1)).equals(kind(right.group(1)));
    }

    private static String kind(String noun) { return "碟".equals(noun)?"盘":noun; }
}
