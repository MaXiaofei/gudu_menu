# 本地验收与回退

基线为第四期独立工作树上的首批实现。未拉入三期 6c40602，未写入其目录、题库或账本。后续同步三期 d66bf10 时已将四期 V110、V111 顺延为 V111、V112，见 [迁移复核](../fix-notebook-migration-collision/review.md)。合并时核对迁移号、TenantTables 和 TenantGuardTest 两处登记。先执行两份迁移再加载服务，旧表无列变动，源树缺 e2e-seed.sql，三期构建副本无新表引用。

## 可复验路径

在 menu-api 分别执行：

```sh
./mvnw test -Dtest=RecipeNotebookTest,TenantGuardTest,ArchitectureGuardTest,DishDraftServiceTest,AgentSuggestionsPreferenceTest,UserPreferenceAppServiceTest,AgentOrchestratorTest,AccountErasureStepsTest,FamilyAppServiceTest,FamilyRecipeConsentApiTest,IngredientServiceTest
./mvnw test -Dtest=MemoryAcceptanceTest
```

主审设计测试和预期，执行窗口仅运行。首次 19 项通过。加入跨页、并发、错版、临时表达等边界后，23 项中 22 通过，temporaryPrefixAndUncertainScope 复现“今天，我不吃香菜”误提取。修复时间范围、别名与代客候选去重，同一断言复验通过。第一条命令 90 项通过，错误、失败及跳过均为零。其中 23 项为第四期入口，67 项为既有回归。内存库执行真实事务、行锁、两次迁移和食材目录查询，未对生产数据库执行任何命令。

- 4.1–4.4：extractionNeverStoresOrRewrites、audienceMatrix、temporaryPrefixAndUncertainScope、memoryAcrossPagesAndAdversarialInputs。候选只返回建议，不自动采纳，冲突交给本人确认。实际应用入口为 advise，旧管理列表不能直接当推荐结果。仅覆盖有限中文表达和常见食材，调用方须明确用餐对象；不确定时传 UNKNOWN。不得把偏好当作过敏安全保障。
- 4.5–4.6：realCatalogMapping 使用真实 IngredientCatalogAppService、IngredientService、映射器与合成隔离表，验证青瓜别名、私有别名、非食用项、删除及无自动建档。qualityRejectsMissingUnsupportedAndInvalid 核对三种菜式、用量、操作及修复。仅匹配本地支持的操作顺序和用量范围，自由改写可能被拦截。限制仅用于候选筛选。
- 4.7、4.10–4.11：proofScopeConfirmationAndInvalidation、proofMismatchAndOutage、concurrentProofConfirmationAndMemberExit、badQualityCannotBindAndOldProofCannotConfirm。绑定后必须由本人确认，凭据和目录每次重验，编辑触发失效，撤销后拒绝重放，删除、退出与注销清理元数据。仅测试构造器注入模拟来源，默认无来源，真实运行无法形成候选。原草稿保持未验证，无知识索引、真实做菜记录或模型调用。
- 4.8：独立验收题在行为实现冻结后编写。20 条合成输入使用相同的合成记忆集合，12 条应使用、8 条应忽略。判分要求内容集合完全一致且无意外候选；不能外推到开放问法或线上质量。

## 回退

关闭 gudu.recipe.notebook.enabled 并重启，保留新表和清理监听器。核查日常入口拒绝、注销仍可清理，勿删表。未切换旧助手，不需要修改三期调度或评测数据。

独立验收仅跑一轮，20/20 通过，应使用 12/12、应忽略 8/8，错误、失败及跳过均为零。与回归合计 110 项。临时日志位于 /tmp/gudu4b-regression.log 与 /tmp/gudu4b-holdout.log，逐类明细位于 menu-api/target/surefire-reports。
