# 结构化创作对已有功能的影响

基于第四期工作树，按真实调用关系归类。下列类名可在 menu-api/src/main/java/com/gudu/xsd/modules 内查找。产品切换与隔离验证分开验收。

## 直接依赖

|已完成功能|证据及变化|必须验证|
|---|---|---|
|小程序云创作、同意与公开食材选择|menu-mini/src/pkg-agent/Creation.vue → api/notebook.ts → NotebookController.create → NotebookFlow.create。现有同意包含选中的公共食材与选项。请求内临时编号不含家庭、账号、真实目录编号。|保留勾选、单次确认、不可自动重发和旧返回格式。新协议如增加外发字段须重审同意。|
|云端生成与拒绝原因|NotebookGeneration.body、generate、parse、checkSteps 当前以字符串用量和步骤反推食材。结构化协议改为编号、数值、单位、步骤引用。|拒绝越界、重复、错误类型、未使用项、空步骤。正文和编号冲突需单独验收。|
|三期按需调度与预算|NotebookFlow 的 SEARCH → PLAN → REVIEW 共用 TaskMeter、RecipeGate、NotebookGenerationBudget。提示变长影响输入、费用和超时。|保持一次生成，拒绝重复任务，关停复核、未知用量留预占、错误不落草稿。旧批次留痕不能覆盖。|
|评测工具|NotebookAuditTrial、NotebookGenerationTest、NotebookStepReplay、NotebookSliceTest 依赖旧格式。|原始样本不改写，新协议独立批号和结果。历史对照须注明样本不完整和版本差异。|

## 间接依赖和回归边界

|已完成功能|传播路径及风险|处理|
|---|---|---|
|本地创作、缺料核对、草稿读写和版本|本地分支走 DraftRules.create，云结果通过 RecipeNotebook.generated 和 DraftRules.edit，再由 bind 写真实编号。Creation.vue 将正文按字符串数组读取。|保留草稿结构。模型临时编号绝不能写作真实目录编号。编辑后旧步骤引用失效，不能用生成时检查为改稿背书。|
|正式菜谱、索引、家庭授权及做菜记录|RecipeNotebook.saveDish → NotebookDishWriter → DishService.saveFull → 同步登记。单位由字典解析。正式保存才会影响家庭可见内容和后续问答。|复核内容安全、食材编号、单位、版本、开关、权限和幂等回执。错误不能新增菜谱或索引。做菜仍绑定正式菜谱。|
|私有验证和质量门槛|DraftQuality.issues 只认三种已核对模板，RecipeNotebook.eligible 使用该门槛。正式保存走 checked，并不自动走 eligible。|结构合格不等于验证通过，不扩大家庭私有知识可见范围。|
|检索问答及步骤依据|RecipeAnswers → RecipeQuestions → RecipeIngredientEvidence 解析否定、动词、原步骤。检索对象是正式菜谱。|保持证据与授权校验。若更改正式步骤格式，原问答和引用定位可能失效。|
|一日计划、购物和推荐|正式食材用量及单位影响后续汇总。ProfileConstraintPolicy 被 PlanWeekTool、SearchRecipesTool、RecommendTonightTool 等使用。|不能让模型自由新建单位或食材。创作路径未调用这套成员约束，不宣称自动排除过敏原。|

## 其他关键词使用点

- RuleIntentPlanner 识别人次、日期、菜单写入、加入食集和做菜意图。可后续评估语义提取，但 VerbalConfirm 与 AgentOrchestrator 的写入确认不能移交模型。
- MemoryAdvice 提取长期偏好、临时要求、对象及冲突。个人记忆、家庭提议审批、遗忘删除均不调用云创作。改成模型提取涉及新的私有数据外发，当前不做。
- DishMentionGuard 判断菜名、RecipeQuestions 识别问法可另建独立题组。RecipeIngredientEvidence 对照原文的依据、敏感信息过滤、内容审核、撤权和费用保护不是可一并删除的语义逻辑。
- 小程序共用入口状态和切家清屏。管理端与跨平台客户端源码未找到直接调用该接口的入口。当前无需修改表结构或迁移历史草稿。

## 关键反例

模型可在步骤引用番茄和白糖两个合法编号，同时在正文写“再加蜂蜜”。编号校验不能发现该错误。原安全规格明确未选油盐糖和汤底要拒绝。单列测试此类冲突，用户已明确接受这一风险，改为页面核对提示；未选编号仍拒绝。
