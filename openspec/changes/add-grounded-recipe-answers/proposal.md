## Why

[六期方案第 2 期](../upgrade-recipe-knowledge/evaluation.md#7-六期组合验收)要求咕嘟只回答用户问到且能从当前菜谱确认的内容。[原文提取](../../../menu-api/src/main/java/com/gudu/xsd/modules/dish/knowledge/RecipeLookup.java)只要命中任一字段便可能标为找到，例如盐的量词存在但指定步骤不存在，不能据此认定两个问题都能回答。

## What Changes

- 在单体后端增加只读问答服务。明确的食材用量、指定步骤和最后一步直接查原文。逐项返回已确认内容、依据和缺口，区分同名、未记录、不可确认和暂停状态。
- 复杂问法只允许模型从本次候选中选择证据。程序核实后按原文组织答案。最多一次补查或纠正，禁止借机增加用户没问的内容。家庭菜谱仅走本地原文路径，既有检索授权不扩展到生成。
- 在隔离评测中接入受限选择流程和计量。用合成样本及模拟模型检验错误引用、答非所问、编造、权限变化与费用上限。准备后续千问适配，真实付费、云端效果与切换单独验收。
- 只交付本地可验证的后端链路。保留现用助手、界面和历史数据，不开放面向用户的新接口。多角色协作、记忆与创作按原计划分期实施。

## Capabilities

### New Capabilities

- `grounded-recipe-answers`（有据回答）覆盖问题拆分、逐项引用、拒答与交付前复核。
- `recipe-answer-evaluation`（回答评测）覆盖受限选择、用量约束、可重复的合成测试及逐题判定。

### Modified Capabilities

暂无已归档规格变更。复用[检索](../upgrade-recipe-knowledge/specs/recipe-retrieval/spec.md)、[家庭许可](../migrate-public-recipe-index/specs/family-recipe-index/spec.md)和[总控](../connect-mini-recipe-consent/specs/mini-ai-shutdown/spec.md)的既有边界。

## Impact

仅涉及后端菜谱知识模块、隔离评测和配套说明。使用现有业务库，不加常驻进程、独立服务或人工用例库。风险高，主要是跨家庭内容泄露、把相似候选当事实、陈旧证据及隐式模型重试。以确定性单测、真实服务与隔离业务表组合测试、恶意模型输出及冻结样本回放验证。人工初估开发 3.8 人日、验证 2.2 人日。须经方案确认后实施。
