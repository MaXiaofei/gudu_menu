# 第五期关停与费用复核

## 结果与复验入口

以 d66bf10 为基线。沿用[首批入口清单和三端验收](../verify-recipe-shutdown/verification.md)，本次不重写第四期文件。第四期仍在开发，组合只代表取得的代码快照。

| 编号 | 实施和验收证据 |
| --- | --- |
| 5.2 | RecipeMonthlyAudit 从一个业务库和指定的隔离评测库按月合计。向量、选证、重排、路由和创作均从 recipe_charge 读取，按用途分组，不叠加任务计量。旧网关只计有能力标识的调用行，分换为纳元。 |
| 5.3、5.4 | 向量与问答在原预占之外，发送前锁月行复查冻结、日期、日限和月限。未发取消，已发保留原费率结算。重复回调、跨月、并发抢占、冻结和读取故障按 RecipeBudgetTest、RecipeAnswerLedgerTest、RecipeBatchBudgetTest 验证。 |
| 5.5、5.6 | 模型网关原有重试与备用路径回归。向量跨重试、索引后台单项、迁移单项、语义检索分页及隔离问答复用最近关闭编号。使用 V85 的已有日志，不改表。 |
| 5.7 | 已发先结算，再查原许可与关停记录。SemanticRerankTest 验证关闭后恢复也不继续生成。RecipeAnswerLedgerTest 验证旧票不可交付、新任务可执行。 |
| 5.12、5.13 | 副本的 RecipeNotebookTest 验证关闭后状态、列表、草稿写入、保存权限及回滚。小程序使用模拟接口核查授权、关停和家庭变化。 |
| 5.14、5.15 | [组合用例](NotebookShutdownCombinationTest.java)在第四期模拟供应商回调内插入关闭和恢复事件，验证拒绝交付。任务和费用明细各记 403000 纳元，对账合计仍为 403000，预占为零。第四期真实业务守护由 RecipeNotebookTest 单独覆盖。 |
| 5.16 | 独立副本包含第四期三个迁移和当前源文件，先核验无重叠文件再复制。在副本后端测试目录的 dish/knowledge 包放入组合用例；常规第五期分支无需第四期类即可编译。 |

## 数据核对约束

[只读核对器](../../../menu-api/src/test/java/com/gudu/xsd/modules/dish/knowledge/RecipeMonthlyAudit.java)用于本地测试和离线核账，调用示例见[独立样本](../../../menu-api/src/test/java/com/gudu/xsd/modules/dish/knowledge/RecipeMonthlyAuditTest.java)。以相同月份、相同业务时区和停止写入的一组快照调用 read。逐一列全评测库，同一库不能用别名重复传入。相同连接标识拒绝重复；月账与明细不符直接报错。缺失网关费用、未结或冻结均不得当成已结清。上月已归档或已清理的数据需从同口径完整快照核对。无外部连接、跨库实时扣款或新增管理页面。

## 本地证据

- 首次复现运行 RecipeBudgetTest 与 RecipeAnswerLedgerTest 共 23 项，原代码 6 项失败，分别为向量降额、迟到、限流重试，以及问答日限、月限、关停后恢复。修复后全部通过。
- 在 menu-api 运行下列命令，1139 通过，失败、错误和跳过均为零。三组依赖专用本地向量库的集成测试明确排除，未计算为通过。
```sh
./mvnw test '-Dtest=com.gudu.xsd.modules.dish.knowledge.*Test,!RecipeMigrationFlowTest,!RecipePgTest,!RecipeIndexV2PgTest,ModelGatewayTest,MiniAiSwitchFlowTest,ShutdownAccessTest,AiBudgetServiceTest,AgentSwitchPolicyTest'
```
- 微信真机、实际向量索引写入、生产和外部模型均未执行。关停从下一次校验起生效，已发请求不能撤回。关闭事件记录必须保留至在途任务结束。未验证生产历史账本完整性，本次真实调用、费用及新增真实预占均为零。
- 刷新第四期副本后，后端 108 项通过，涵盖 NotebookShutdownCombinationTest、SemanticRerankTest、RecipeNotebookTest、MemoryAcceptanceTest、NotebookDishIntegrationTest、NotebookGenerationTest、RecipeBudgetTest、RecipeMonthlyAuditTest、RecipeAnswerLedgerTest、RouteTrialTest、MiniAiSwitchFlowTest、ShutdownAccessTest。小程序 22 项通过，覆盖 notebook、feature-switch、ai-entry-hidden、agent-races。两组无失败、错误或跳过。构建工具有配置弃用提示。组合测试与独立测试有重复，不累加。正式合并时应复跑最终第四期版本。

## 第四期最终创作协议复验
沿用第四期工作树 fix-notebook-dispatch 修复。RecipeBudget.canSend 复用于向量和创作，新增票据对应预占金额和月行余额一致性检查。与第四期同基线三方合并结果无冲突。组合用例已更新为正常、关停后恢复、旧响应格式三项对照，分别验证成功、关停拒绝和格式拒绝。旧组合结果不能替代此次验证。

本次第五期独立 1143 项、组合副本 164 项均通过，失败错误跳过均为零，覆盖重叠不相加。原独立命令追加 TenantGuardTest 和 ArchitectureGuardTest，仍排除三组专用向量库测试。组合副本已包含第四期 NotebookDispatchTest 等反例。日志 /tmp/gudu45-phase5.log、/tmp/gudu-fixed-45.bUzJ9I/combined.log。未执行外部模型或生产验证。
