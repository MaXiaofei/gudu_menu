# 菜谱选证与重排序的本地复验

本页覆盖二期已通过离线验证的问答机制。仅在隔离测试中注入模拟响应，正式助手没有切换。云端选证质量尚未通过验收。这里的分数与费用均由脚本给出，不能用于生产配置或对外报告模型准确率。

## 复验步骤

在仓库根目录执行，使用后端现有构建环境。测试会创建临时数据库，自动加载 [V106 隔离试验表](../sql/V106__recipe_answer_attempt.sql)，无需连接业务库、配置密钥或在生产环境执行脚本。只查看本次命令成功后生成的报告。

```sh
cd menu-api
./mvnw test -Dtest='QwenEvidenceTest,QwenRerankTest,QwenSemanticProtocolTest,QwenAnswerCasesTest,Semantic*Test,RecipeAnswer*Test,RecipeQuestionsTest,RecipeSelectionTest,TenantGuardTest,ArchitectureGuardTest' &&
  cat target/recipe-answer-replay.txt target/recipe-semantic-replay.txt target/recipe-rerank-replay.txt
```

## 运行边界

- 用量和明确步号直接读取原文。测试中的单动作题使用同一道合成菜谱的完整步骤，保留条件、否定和冲突上下文。多个动作先澄清，家庭私有资料不进入选证请求。
- 多步重排演练最多请求一次排序和一次生成。按文档索引回映分数，最低分与最大分差共同确定允许引用的编号。生成后逐项复核同一集合，任一编号不合法即拒绝整答。不自动改选最高分，不调用审核模型。
- 排序和生成分别预占与结算。重复任务、开关关闭、授权过期、证据变化和预算不足时停止。发送前失效释放预占，已知用量照常结算，未知用量冻结预占并阻断后续发送。测试账本不保存菜谱正文。
- [隔离执行器](../src/test/java/com/gudu/xsd/modules/dish/knowledge/SemanticTrial.java)只在测试中装配。[选证协议](../src/main/java/com/gudu/xsd/modules/dish/knowledge/QwenEvidence.java)和[重排协议](../src/main/java/com/gudu/xsd/modules/dish/knowledge/QwenRerank.java)负责构造和解析报文，均不发起网络请求。

## 如何解读结果

原问答回放包含 29 题。单次语义回放包含 24 题，其中 12 题摘录原文，12 题拒答。另有[10 题成对回放](../src/test/java/com/gudu/xsd/modules/dish/knowledge/SemanticRerankTest.java)，刻意固定了若干错误选择，观察分数门槛能拦下哪些错误。

| 指标 | 原选证 | 重排后 |
| --- | ---: | ---: |
| 正确引用 | 5 | 4 |
| 错误引用 | 5 | 1 |
| 可答未答 | 0 | 3 |
| 正确拒答 | 0 | 2 |
| 模拟重排次数 | 0 | 10 |
| 模拟生成次数 | 10 | 7 |
| 模拟总费用（元） | 0.000560 | 0.000692 |

分数门槛拦下了“切碎”误选“装盘”的低分错引，但也可能误拒有效的等义描述。高分证据仍可能互相矛盾。保留这些负例，避免把结构正确、少调用或多拒答当作模型质量提升。需要独立真实验收才能决定是否启用。
