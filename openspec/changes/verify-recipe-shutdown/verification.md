# 第五期独立批次验收

## 5.1 入口和费用核查
以[原入口清单](../connect-mini-recipe-consent/entry-checklist.md)为基线。小程序底栏、会话与录音、跟做、余量拍照、餐程、营养、家庭撤回和普通入口按总控与子项分开检查。管理端功能开关页调用批量接口，小程序只回一行总控。服务端由运营权限切面拦截，开关服务记录操作人和原因。营养估算和发帖帮写也在六项中。独立内容审核不改策略。

| 路径 | 计量与关停位置 | 后续验收边界 |
| --- | --- | --- |
| 旧助手、识别、餐程等 | ModelGateway 处理发送、重试、备用请求及交付。AiBudgetService 经 MybatisAiSpendReader 读取 ai_call_log 已计费用 | 日费用按分读取，尚未证实所有旧调用与隔离评测共享月度硬上限 |
| RecipeLookup、RecipeWorker、RecipeMigration、RecipeTrialRunner | CloudVectors 调用 RecipeBudget 预占、发送、结算，未发送释放，未知保留。日检查合并旧费用和本库 recipe_charge，月账为 recipe_month | 预占后降低日限或跨日，再放行发送线程，需验证零外发和释放预占 |
| 选证、重排 | RecipeAnswerLedger 记录尝试和费用，发送前检查授权及冻结状态 | 复核下调月限后是否仍发送。关停再恢复后返回旧响应，需验证只结算不交付 |
| 多角色评测 | RouteLedger 保存关闭事件版本及授权期限，RouteModel 同时经过 TaskMeter 任务限制 | 同一尝试按费用明细计一次，任务计量不可再次累加。隔离库之间尚未合计 |

静态风险还包括 CloudVectors 和 RecipeWorker 仅按当前许可复查时可能漏掉中途关停。建议以延迟响应及限流重试模拟关闭再恢复，校验旧结果不落库、无后续请求。以上风险未动态复现，归入 5.2–5.7，不能据此放行切换。

## 5.8–5.11 本地验证
- S1 小程序原测试新增空响应反例后 9 通过、1 失败，草稿箱从关闭变成开启。现保留普通项已知值，异常时智能入口关闭。补测空对象、数组、错误类型、部分字段、恢复。运行 test/utils 下 feature-switch、feature-refresh-timing、feature-matrix、agent-tab-timing、recipeConsent、entry-flash 和 test/pages 下 ai-entry-hidden、agent-races 共 238 通过。含旧响应、旧链接、手动入口和模板守护，构建工具有弃用提示。
- S2 管理端原测试加入夹带回执后 3 通过、1 失败。按服务端单行契约拒绝附带子项和伪装为本端的其他端键。运行 utils 下 miniAiMaster、featureSwitch、featureSwitch.matrix 及 api 下 featureSwitch 共 27 通过。
- S2/S3 后端运行 ShutdownAccessTest、RecipeBudgetTest、RecipeBatchBudgetTest、MiniAiSwitchFlowTest、FeatureSwitchAppServiceTest、FeatureSwitchMatrixTest、AgentSwitchPolicyTest、AiBudgetServiceTest 共 52 通过，另 ModelGatewayTest 16 通过。真实权限切面配模拟账号与服务验证越权零调用，隔离库验证关停、恢复及审计，模拟模型验证重试、限额和迟到处理。
- 共 333 项，失败、错误和跳过均为零。仅本地，未连生产、外部模型或微信真机。普通功能验证到入口和状态层，未实机完成菜谱编辑或采购交易。无新增付费或预占。
