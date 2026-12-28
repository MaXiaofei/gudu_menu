# 菜谱索引运行说明

默认关闭付费与向量读取。授权原文查询继续工作。本文适用于本地迁移验证，新索引云端验证、生产切换和微信真机关停尚需独立验收。历史质量记录见[第五版隔离复验](../../openspec/changes/upgrade-recipe-knowledge/cloud-validation-v5.md)，其结果仅对应旧评测空间，不能作为新版放行凭据。

## 菜谱有据回答

二期只提供内部只读问答和隔离回放，用量与步骤从授权原文逐项取得。家庭向量同意不授予生成许可。正式对话仍由旧助手处理。见[本地复验步骤](../../openspec/changes/add-grounded-recipe-answers/runbook.md)与[验收范围](../../openspec/changes/add-grounded-recipe-answers/verification.md)。

[食材与动作复核](recipe-ingredient-evidence.md)记录同义名称、指代和不同食材的拒答边界，并将模型原始选证与保护后的引用分开计分。

### 重排与单次语义判断（仅本地模拟）

多步动作题可在隔离演练中先做一次重排。排序和生成分开计费，任一阶段关停或失效均停止。分数只在当前请求内限制引用，不能替代语义判断。见[重排序验证记录](../../openspec/changes/validate-qwen-recipe-answers/rerank-validation.md)。未装配线上排序客户端，不复用旧版授权。

精确查询直接引用原文。合成菜谱的单动作问题最多调用一次生成模型，由模型判断语义并选择步骤，服务端只展示通过校验的原文。合法编号仍可能指向无关步骤，[千问 3.8 快速版隔离验证](../../openspec/changes/validate-qwen-recipe-answers/flash38-validation.md#q31-独立验收与结论)通过时序和两组回归，独立组 7/8，仍未达到完整验收条件。见[验证记录](../../openspec/changes/validate-qwen-recipe-answers/semantic-validation.md)和[复验手册](../../openspec/changes/validate-qwen-recipe-answers/runbook.md)。

[真实联合验收记录](../../openspec/changes/validate-qwen-recipe-answers/joint-validation.md)显示开发组在首题基线生成结算后中断，尚无完整的成对结果。模拟阈值不得用于生产。

### 历史千问隔离试验（冻结）

2026-12-22 [合成题实测](../../openspec/changes/validate-qwen-recipe-answers/cloud-validation.md)开发组 2/2、验收组 6/8。翻面时序和无依据拒答各错一题，未达到全对要求。保留本地规则，不启用云端选证。两批已执行完毕，保留隔离账本，不得补跑。

后续[离线引用检查](../../openspec/changes/validate-qwen-recipe-answers/action-validation.md)已拦截上述两次误选。独立抽查 16 条，误放 0 条，漏掉 5 条有效依据。引用过滤只用于隔离评测，不能据此解除上线限制。

[漏答复核](../../openspec/changes/validate-qwen-recipe-answers/recall-validation.md)已恢复这 5 条原文，但最后 24 条新样本全部被拒。该轮独立验收失败。

[动作定位复验](../../openspec/changes/validate-qwen-recipe-answers/context-validation.md)保留首次 32 条全部拒答的记录。返工后另测 32 条，正确判断从 22 条提高到 24 条，误放 0 条，仍漏答 8 条。仅限离线评测，不接入正式服务。

[多分句复验](../../openspec/changes/validate-qwen-recipe-answers/phrasing-validation.md)在上轮题目上恢复 5 条，最终独立题两版均为 19/32，未通过。

[最新分句与连续操作复验](../../openspec/changes/validate-qwen-recipe-answers/chain-validation.md)未通过，第九轮独立题全部拒答，仍不接入正式服务。

使用[隔离命令](../../openspec/changes/validate-qwen-recipe-answers/runbook.md)复查本地规则和合成步骤的证据选择。默认只预检。原 29 题与新增的 10 道对照题独立判定，详见[本地结果](../../openspec/changes/validate-qwen-recipe-answers/verification.md)。[第 106 号脚本](../sql/V106__recipe_answer_attempt.sql)在隔离库增加运行和尝试明细，输入与输出分别记价。生成预留与向量预留在同一账本时共用月限额。本次不迁移生产库。

## 小程序紧急关停与回退

后台“功能开关”沿用 `PUT /admin/feature-switches/batch`（批量开关接口）。指定 `platform=mp`（小程序）时只切换 `ai.master.enabled.mp`（小程序总控），关停须填写原因。恢复仅解除总控，六个子项各自保留配置。通过 `GET /feature-switches`（用户开关状态）核对 `aiMaster`（总控）和六项有效值。未配置总控行时兼容原配置，读取失败时阻止智能调用。菜谱向量和新增授权还要求 `agent.chat.enabled.mp`（小程序助手）显式开启。开启总控不会授予家庭权限、启用付费或放行索引。

先升级服务端，再升级后台和小程序。若关停后仍有新外发或出现错误授权，保持总控关闭，暂停付费配置，核查审计和账本，按[入口清单](../../openspec/changes/connect-mini-recipe-consent/entry-checklist.md)确认普通功能与撤回可用。旧服务不识别总控，降级前须记录六项原值并分别关闭，确认付费配置已停。恢复后先核对实际开关与授权版本，禁止自动重放旧请求。详见[本地验证记录](../../openspec/changes/connect-mini-recipe-consent/verification.md)。

## 配置与授权

保留已有密钥、总开关、读取开关、隔离开关、月额度、单词元价格、块数上限和相似度阈值配置。新增六项默认留空或为零，配置须由运维依据实际环境核准。

| 参数 | 用途 |
| --- | --- |
| `GUDU_RECIPE_RELEASE_BATCH`（放行批次） | 允许读取的批次标识清单，英文逗号分隔，默认留空 |
| `GUDU_RECIPE_CAPACITY_DB_IDENTITY`（向量库身份） | 由当前库名、服务端地址和端口按 `库名@地址:端口` 拼接 |
| `GUDU_RECIPE_CAPACITY_FREE_BYTES`（向量库可用字节） | 已核准的可用空间 |
| `GUDU_RECIPE_CAPACITY_EXPIRES_MS`（容量依据到期时间） | 毫秒时间戳 |
| `GUDU_RECIPE_BUSINESS_DB_IDENTITY`（业务库身份） | 业务库驱动实际返回的连接地址的 SHA-256（安全散列算法）十六进制摘要，只填摘要 |
| `GUDU_RECIPE_BUSINESS_FREE_BYTES`（业务库可用字节） | 已核准的业务库空间 |

密钥只存受控环境。外发须同时满足总开关、产品开关、有效用途许可和预算。公共许可与逐户家庭许可分开，查询还需独立查询许可。家庭必须由当前主理人明确同意，且平台家庭许可有效。成员关系仅决定原文可见性。私有单菜画像不得外发，历史与画像不能拼入查询。家庭检索副本仅含必要菜名、食材名称及别名、用量单位和步骤。自由文本筛选不能保证识别所有敏感信息。

家庭接口 `GET /family/current/recipe-index-consent`（查看授权）返回告知及确认标识。主理人以 `PUT`（确认或续期）提交 `confirmation`（确认标识）、`noticeVersion`（告知版本）、`durationDays`（期限天数）。以 `DELETE`（撤销）提交 `version`（所见授权版本）。撤销立即阻止读取，旧版索引随后清理。已发送给供应商的请求无法撤回。

## 预检、执行与放行

1. 备份后先核对业务库第 102 号基线，再按顺序应用[103 号家庭授权](../sql/V103__family_recipe_consent.sql)、[104 号迁移任务](../sql/V104__recipe_migration.sql)、[105 号费用关联](../sql/V105__recipe_charges.sql)。向量库使用 `sql/pgvector/recipe.sql`（向量库建表与升级脚本），停用旧写入进程。旧向量与账本保留。检查空间依据、模型价格、日月额度及许可。当前仅在隔离环境验证。
2. 平台超管调用 `POST /dish/vector/migration`（迁移操作）。以 `operation=scopes`（列出范围）取得不透明范围标识。用 `operation=plan`（预检）和 `id`（标识）逐页继续，直到计划就绪。每批仅公共或单户，不能指定家庭编号。核对目标数、空间、请求次数及费用。
3. 同一超管用 `operation=confirm`（确认）提交 `id`、`token`（凭证）、`attempts`（尝试次数）和 `nano`（纳元上限）。凭证五分钟有效，额度或原件变化须重新预检。用 `operation=status`（进度）和 `id` 查询。读取进度不会发送模型请求。
4. 完成两轮核对后仍不可读取。经独立审批配置读取开关及放行批次，再以 `operation=release`（放行）和 `id` 操作。放行受当前许可和范围版本约束。增补批次时保留仍有效的已放行标识。移除某批标识并使配置生效后，对应范围立即停止向量读取和增量发送。清空清单关闭所有范围。

## 恢复与回退

- 受阻时先核对原因、原件修订、向量水位和完整块清单。费用未知时按尝试编号核账，未结算保持冻结，禁止自动重放。仅在原计划与授权仍有效时使用 `operation=resume`（恢复）和 `id`。额度不足或输入变化需新计划。
- 越权、预算超限或质量异常时关闭读取及付费能力，按现有产品开关关停入口。保留原文查询、账本、版本和检查点。核查撤权、下架、删除及转家庭后的状态。不要清空水位或切回旧向量空间。已撤权数据按原家庭和授权版本清理。
- 旧 `/dish/vector/rebuild`（重建入口）仅用于兼容进度提示，不能绕过确认。只读核对不发模型请求，未知来源保留待核实。旧评测仍使用旧空间和隔离专库，旧校准不能解锁新版。
- 固定向量仅验证本地调用链、隔离和判分。真实云质量、生产容量、费用、告知筛选及跨端关停须另行验收。推荐仅在本地使用历史排序，无证据的相似候选不能作为事实引用。
