用途为用户确认的专项评审和扩测。题组覆盖尚未验证的三种做法，按优先顺序串行。入口仅测试源码，不允许传入替代题目。固定单题上限与总额分别校验。评测停止仍报告所有题的状态。

## 结论

暂不建议开放第四期写入。下表是本轮审查的反例，均未修复；未发生生产写入、真实撤权或用户资料泄露。行号基于第四期工作树。源码相对 menu-api/src/main/java/com/gudu/xsd/modules 或 menu-mini/src。

| 优先级 | 实际行为与证据 | 建议修复和放行条件 |
|---|---|---|
| 高 | dish/NotebookDishWriter.java 第 42、68–69 行，菜谱写入开关只在内容审核前判定。模拟审核时关闭开关，saveFull 仍被调用。agent/recipe/RecipeGate.java 的末次校验只覆盖助手开关，没有检查写菜谱。 | 在保存事务中从源数据核对写入开关与关停版本，覆盖关闭又恢复、慢审核和回滚，菜谱、回执及索引新增均须为零。 |
| 高 | agent/application/notebook/RecipeNotebook.java 第 205–206、310–313 行，原黄瓜草稿同一修订在模拟目录别名改变后，写入回调实际收到苦瓜一根和食盐两克。 | 绑定用户确认的食材编号、名称及单位，保存前比对，变化则停止并展示差异，重新确认后才写入。 |
| 高 | api/notebook.ts 第 34–41、91–92 行，模拟账号和家庭未切换、审批权限撤回后写入被拒，页面仍保留他人待审正文。不是服务端允许越权审批。 | 权限拒绝清除所有受限数据及编辑状态，重新读取能力；权限未知时禁止继续展示。 |
| 中 | agent/application/notebook/MemoryAdvice.java 第 106–113、129–132 行，家庭已批准不吃香菜、个人列表为空时本人同句返回 DUPLICATE，pkg-agent/Memory.vue 不再提供个人保存。 | 个人候选仅按本人记录判重，家庭冲突另提示。验证家庭撤回后本人确认过的记录仍可用。 |

### 复现与边界

- 后端显式执行 `./mvnw test -Dtest=NotebookReviewProbe`。三项业务断言失败，错误和跳过为零。开关用模拟服务，映射变化用模拟目录和真实草稿隔离表，判重走真实业务入口。此类不在默认测试命名范围内。日志 /tmp/gudu4audit-probe.log。
- 小程序执行 `GUDU_NOTEBOOK_AUDIT=1 npm run test -- test/api/notebook-audit.spec.ts test/api/notebook.spec.ts`。原有三项通过，新增一项失败。模拟服务端拒绝，不是真机测试。日志 /tmp/gudu4audit-ui.log。
- 预检 `./mvnw test -Dtest=NotebookAuditPreflightTest,NotebookGenerationTest` 共 10 项通过，无错误、失败、跳过。覆盖授权、出站结构、预占、异常、超限、重复批次、停止及跨题终止。日志 /tmp/gudu4audit-pre.log。
- 真实批次只运行一次，明细见[扩测结果](results.md)。没有执行生产测试或改动业务实现。审查完成与缺陷修复分开计。
