# 咕嘟菜谱智能体进度

二期开发按已知问题暂缓处理的决定收尾，可进入三期。复杂问法的单次选证独立验收为 7/8，[第 20.5 项](tasks.md#20-单次选证与独立验收)保留未通过状态。千问 3.8 快速版仅用于隔离评测，线上助手仍按原版本运行。

| 阶段 | 当前结论 | 任务与证据 |
| --- | --- | --- |
| 一期 · 菜谱知识 | 检索、索引迁移及配套授权和关停已提交开发分支 | [检索 20 项](../upgrade-recipe-knowledge/tasks.md) · [迁移 12 项](../migrate-public-recipe-index/tasks.md) · [小程序 9 项](../connect-mini-recipe-consent/tasks.md) |
| 二期 · 有据回答 | 本地问答和食材复核已推送。已换千问 3.8 快速版，最新时序和回归 20/20，独立组 7/8，真实冲突 7/7 | [本地问答 8 项](../add-grounded-recipe-answers/tasks.md) · [当前任务](tasks.md#20-单次选证与独立验收) · [3.8 独立验收](flash38-validation.md#q31-独立验收与结论) · [五批实测和交付记录](opposition-validation.md#第五次联验与交付结论) · [食材校验](../../../menu-api/docs/recipe-ingredient-evidence.md) |
| 三期 · 多智能体 | 已实现三组内部编排与两种独立操作，隔离千问开发 6/6、独立 18/18。两轮追加复验已完成，累计 30 项。库存归属、限时组合、单位绑定与编辑后撤销已通过本地验证，入口默认关闭 | [三期任务](../compare-recipe-agents/tasks.md) · [追加复验](../compare-recipe-agents/verification.md) · [对照结果](../compare-recipe-agents/results.md) · [调度方案](../upgrade-recipe-knowledge/agent-routing.md) |
| 四期 · 记忆与创作 | 记忆、审批、创作草稿及正式家庭菜谱保存已接通，默认关闭。独立私有知识闭环按用户决定暂缓 | [四期任务](../integrate-recipe-notebook/tasks.md) · [验证记录](../integrate-recipe-notebook/verification.md) |
| 五期 · 关停与费用 | 先期已有部分控制，仍需全入口联动和总费用验收 | [配套关停](../connect-mini-recipe-consent/tasks.md) |
| 六期 · 切换与废弃 | 待新旧对比、回退验证后再切换和标记废弃 | [组合验收](../upgrade-recipe-knowledge/evaluation.md#7-六期组合验收) |

## 二期完成条件

每题一次生成。两组回归均要求八题原始引用全对，两道冲突全部识别，且保护后不得错引或误拒。都通过才发送新的独立八题，沿用相同标准。原始回答、离线对照和独立验收分别记录，质量是否通过以[第 20.5 项](tasks.md#20-单次选证与独立验收)为准。

真实选证上线前仍须解决条件同义改写导致的漏答。“若过咸再兑汤”未选中“如果过咸就兑汤”。另有不同食材误标反证的风险。原独立组已使用，只能用作回归。后续须在策略冻结后编制新的独立题。

## 哪些决定需要确认

- 已确认范围内的修复、实现、测试和记录由助手连续处理。本项目合成数据的有限费用评测按已委托范围执行，预先固定上限，结束后对账。
- 新功能方案、改变验收门槛、扩大外发范围或新增权限时，集中说明影响及选项。推送按仓库账户规则执行。上线单独授权。
