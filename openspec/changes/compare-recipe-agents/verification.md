# 三期验证证据

## 第一轮后端回归

在 `menu-api` 用仓库包装器和本机已有中央仓库缓存离线执行，`-s` 指向临时空设置，未修改用户全局镜像。第一次默认离线镜像无法匹配缓存，没有启动测试。

- 首次编译后 50 项，10 个断言失败、14 个错误。架构守护发现采购直接调用其他模块的字典、食材和流水映射器，已退回改用所属模块服务。食集、采购与做菜的锁定读取改为条件查询，测试桩改成核对行锁与目标数据。未放宽原断言。
- 第二次 125 项，4 个断言失败、20 个错误。聚餐及评价的旧桩没有模拟带锁读取和关联食集校验。已补桩并验证评价保存前锁定食集。
- 首轮隔离业务流程 8 项中 2 个错误。新建采购单错误依赖登录会话，改为使用服务端已验租户。并发确认遇到序列化冲突，只对已回滚的短事务进行一次有界重读，禁止复发模型。
- 复验 `./mvnw -s /tmp/gudu3-offline.xml -o test -Dtest='DayFlowTest,TaskMeterTest,RecipeRouterTest,MenuServiceTest,ShoppingServiceTest,CookServiceTest,Together*Test,MenuPrepServiceTest,ReviewServiceTest,TenantGuardTest,ArchitectureGuardTest'` 共 128 项全部通过，零跳过。路由拒绝目标缺失、非法依赖与循环。限额覆盖并发末次、重放、恢复、计费和边界。日志 `/tmp/gudu3-test4.log`。
- 独立的本机 MySQL（关系数据库）8.4.13 空库，临时账户仅可使用合成库。运行 `DayFlowTest` 三项全部通过，零跳过，日志 `/tmp/gudu3-mysql1.log`。覆盖三餐、跨家庭候选过滤、单独勾选与提交、分开撤销、修改与取消、版本失效、关停再恢复、并发确认、重新构造服务后重放和已编辑拒撤。实际使用服务、租户拦截器和关系库，旧表用映射元数据搭建最小合成结构，新增迁移执行两次。未连接生产，未验证完整线上数据或客户端。

## 冻结与预检

- [旧题逐项口径](applicability.md)在配对前确定。新增题以 DayPairTest 的 QUESTIONS 为准，前八题为菜谱和余量，后十六题为查找后规划或继续业务操作，最后九题额外检查写入或拒写。所有组直查仅一步。单角色规划自行查找和规划，固定组做额外复核和验证或库存，按需组只在出现额外硬条件或采购时转交。逐题验证角色、来源、筛选约束、工具执行和最终库状态，任一不符即失败。首轮使用后降为回归，返工不能抹除首轮结果。
- 规范守护首次 9 项中 1 项失败，四处强制事务缺显式回滚声明。打回后离线预检和三类守护 9 项全过，协议模拟涵盖 24 个请求、错误编号、迟到回包、未知用量、冻结摘要和重复批次。日志 /tmp/gudu3-cloud1.log 与 /tmp/gudu3-plan.log。
- 本次只比较隔离候选选择，所有组每题最多生成一次，其他模型零次。每次输入 1024、输出 96，单次 0.0010784 元，三期合计最多 24 次、0.0258816 元。开发批 2 题 6 次 0.0064704 元，请求摘要 `04f540ac3a84a7d6ad64825e326ecdddcd03006831757917302ff7a6fdf410d0`。6 次全部正确且无未结方可启动独立 6 题 18 次 0.0194112 元。按原顺序严格比对局部编号，空数组只通过无依据题。协议异常、关停、预占异常均停止，已占批次不补跑，不发送家庭数据。

开发批 `d4ed366a-7757-415d-bdaf-b3508a214519` 实际已发并结算 6 笔，601 入、40 出，0.0005888 元，未知与预占均 0。6/6 正确。独立批摘要冻结为 `899a7af45edb4385f6648c712d571913f710c5284a15fc3f9aefaea51616bea9`，继续沿用同一计费库与冻结模板，最多 18 次。

## 配对首轮、故障复验与独立批

- 首次编译快照 `/tmp/gudu3-pairs0.csv` 99 行全部通过，分母为新增 24 和旧版子项 9 各三组。首次预热与正式资源轮分开。后加稳定性检查只作回归。
- 补故障测试前主审修复库存读失败吞掉独立菜单的问题。库存读取异常只展示不可采购的缺口，不生成采购动作。预览时改为按实际食材批量查，无库存依赖的菜单跳过库存。双预览仍核对原档位。过期回执保留对象编号，短效详情与撤销凭据按需清除。
- 内存库和业务流程合计 17 项通过（`/tmp/gudu3-flow2.log`）。新的本机空库 9 项全部通过（`/tmp/gudu3-mysql2.log`），含第一餐写入后第二餐故障的整笔回滚与恢复、并发确认与取消唯一胜者、角色改变、失权拦截、旧单追加和撤销不动原项、超时清理、库存读失败。新表两次执行，无受跟踪种子脚本需要改列。
- 主审另写的限制测试首次 5 项中 1 项失败，`/tmp/gudu3-planner0.log`。旧周餐程对高血脂有定量约束，只有少油标签不足以支持该约束，打回业务窗口按缺证排除。未修改判定门槛。
- 独立批 `85702bf2-571e-4076-8f58-6d339756ea70` 发出 18、结算 18，1986 入、147 出，0.0019857 元，18 个选择与冻结答案一致。两批共 2587 入、187 出，0.0025745 元，24/24 完成，零重试、零备用、零未知、零未结预占。账本留在后端忽略目录 `data/recipe-agent-compare`，不入库。协议内容与开发、独立批均不重跑。

## 终验与返工明细

- 第三轮 36 项中两项失败，见 `/tmp/gudu3-reg3.log`。新增加的原文定位断言写成不带编号的步骤类型。根据二期 RecipeLookup 和 RecipeQuestions 的字段约定改为精确匹配 `step/1` 和 `ingredient/41`，保留原件与原文断言。另一处是两个任务同时向同一单追加，内存库返回两个成功。原业务库实测 11 项全过（`/tmp/gudu3-mysql3.log`），仍按缺陷处理。在 V108 增加家庭和目标单版本，按快照条件递增且保留业务行锁。高血脂缺证负例本轮已通过。
- 额外修正独立采购单的起止日使用规划日、其他单同项只提示、别名歧义保守禁选、食材和采购单位按编号批量加锁。既有真实批次完成后，补强隔离评测的关停日志与许可到期值前后核对。离线复验包含关停后再开、飞行期间撤权、跨月原月结算、日切前拒发、费率篡改和重复尝试。
- 第四轮 37 项中仅新配置测试失败，见 `/tmp/gudu3-reg4.log`。容器给模拟成员服务的继承字段注入了未装配的映射器。改为预先注册已构造的替身，验证开关缺失和关闭时无装配、开启后仅一个入口，启动不访问数据库或模型。清单并发、原文定位和本机临时库 11 项复验通过（`/tmp/gudu3-mysql4.log`）。
- 最终三期与守护 39 项全部通过（`/tmp/gudu3-reg5.log`），含 12 项真实模块流程、7 项隔离协议、5 项规划、5 项计量、3 项路由、1 项配对、1 项装配及 5 项架构和规范检查。三份新迁移在全新本机业务库重复建表，12 项业务流程另行全部通过（`/tmp/gudu3-mysql5.log`），含再次确认竞争、两个不同任务并发追加、使用食集及入库后禁止整体撤销。事务由动作服务开启，实际业务映射和租户拦截器读写最小合成表，未启动完整生产容器。
- 同版本后端源码隔离副本旧能力 234 项全过，含食集、做菜、聚餐、备菜、评价、采购、成员权限、原助手、周餐程、小程序总控、二期问答及计费，`/tmp/gudu3-old.log`。最终离线合计 273 项，另在本机业务库复验 12 项，均零失败、零错误、零跳过。重复运行不叠加到唯一测试数。
- 独立进程资源轮 `/tmp/gudu3-perf.log` 和 `/tmp/gudu3-sample.log`，采样进程以测试进程号为准。主要数据已保留在[结果与原始明细](results.md)，临时日志只供本机追溯。运行后停止临时服务并清理临时数据库，不删除隔离计费账本。未接生产、未接入客户端、未更改线上开关。

### 可复现命令

使用后端目录和仓库包装器。当前机器追加临时空设置及离线选项，通用命令见[操作说明](operations.md)。后端既有能力执行范围如下。

```sh
./mvnw test -Dtest='MenuServiceTest,ShoppingServiceTest,CookServiceTest,Together*Test,MenuPrepServiceTest,ReviewServiceTest,RecipeAnswersTest,RecipeQuestionsTest,RecipeBudgetTest,RecipeAnswerLedgerTest,RecipeBatchBudgetTest,MealPlanAppServiceTest,MealPlanDomainTest,MealPlanSwitchPolicyTest,MealPlanOfflineDishTest,AgentOrchestratorTest,AgentSwitchPolicyTest,ActionDeskTest,ActionClaimGuardTest,ActionPickTest,PlanWeekSwitchTest,AgentReviseSwitchTest,MiniAiSwitchFlowTest,QwenFlash38EvidenceTest,QwenFlash38LedgerTest,MpPermissionServiceTest'
```

## 三期交付后复核基线

首轮基线取已推送的 `6c40602`，在隔离副本只加入主审新编的反例与正向对照。用例先在原业务实现上运行，再用同一份副本覆盖修订后的指定文件。未带入工作区其他改动。原 24 次真实请求和冻结题组均未重跑，试验命令的外部传输用本地替身。

- 复现命令为 `./mvnw -s /tmp/gudu3-offline.xml -o test -Dtest='DayFlowTest,TaskMeterTest,RouteTrialTest'`。共 35 项，失败 9、错误 0、跳过 0。原始日志 `/tmp/gudu3-audit-before.log`。配料冲突、负时长和错误分组各 1 项，修改非法数量、单位、空明细各 1 项，未知用量与超额各 1 项，最后一笔结算后撤权仍能标成功 1 项。
- 原空白食材测试用了恰好出现在菜名中的禁用词，旧版因菜名提前排除，不能证明缺证被拦。主审将这一个干扰词改为无关词，保留应排除该菜和不得采购该项的断言。按 `-Dtest=DayFlowTest#blankFoodNameIsNotUsableEvidence` 在原版独立复现，1 项失败，错误和跳过为零（`/tmp/gudu3-audit-blank.log`）。两次合计定位 10 个可击穿基线的测试方法，同一测试重复运行不累加总样本。
- 返工中补上异写到异写、中文全角空格、最后一笔回复与批次收尾之间出现本地停止标记的对照。步骤只做保守否决，不能用新增步骤推导采购物料。承认误拒风险，明确否定、可选描述或被引述用词也可能触发排除。

### 三期追加复验结果

主审对照修订前失败记录和最终代码，确认实际执行副本的 8 个业务文件及 4 个测试文件均与工作区逐字节一致。低成本执行窗口只运行指定命令，未改门槛或样本。

| 任务 | 最终结果 | 核对内容 |
|---|---|---|
| 6.1 | 基线共 10 个测试方法能捕获旧行为 | 首轮 9 个，排除菜名干扰后另确认 1 个 |
| 6.2 | 限时、空食材名、字典分组、步骤冲突均通过 | 含零准备时间、分钟和溢出、同义异写和全角空格、保留独立菜与采购项 |
| 6.3 | 采购修改及提交通过 | 错误数量、未知或错误分组的单位、空元素不覆盖原修订。最大合法量可预览，单位变化阻止确认，合法尾零可提交 |
| 6.4 | 同任务预占及批次结束通过 | 已发送保留，未发释放，其他任务不受影响，超额仅计一次，关停、撤权不放行，失败可封账 |
| 6.5 | 离线 118 项通过，本机业务库另复验 20 项通过 | 两次均零失败、零错误、零跳过。原架构守护、采购服务、问答、周餐程和开关回归包含在离线总数中 |

本地隔离执行以下后端命令。临时设置文件仅包含空设置，使用本机依赖缓存。业务库复验用专用本机 MySQL（关系数据库）8.4.13 和一次性空库，按[操作说明](operations.md)设置进程变量，业务表为最小合成结构。原始日志分别为 `/tmp/gudu3-audit-after.log` 与 `/tmp/gudu3-audit-mysql.log`。

```sh
./mvnw -s /tmp/gudu3-offline.xml -o test -Dtest='DayFlowTest,DayPlannerTest,DayPairTest,RecipeRouterTest,TaskMeterTest,RecipeAgentConfigurationTest,RouteTrialTest,ShoppingServiceTest,TenantGuardTest,ArchitectureGuardTest,AlibabaStandardGuardTest,RecipeBudgetTest,RecipeAnswersTest,MealPlanDomainTest,AgentSwitchPolicyTest,MiniAiSwitchFlowTest'
./mvnw -s /tmp/gudu3-offline.xml -o surefire:test -Dtest=DayFlowTest
```

[复验明细](evidence/follow-up.csv)按 33 个场景、三组各执行一次，与[首轮资源记录](evidence/local.csv)的第零轮逐条比对。99 条的题号、分组、是否通过、工具、交接、角色、生成、向量、重排、重试和模型费用均一致。此轮属于回归，未增加独立题数量，也未重新测定性能排名。试验为本地模拟，新增云请求、费用和未结预占均为零。

## 第七组三期修复复现

所有副本从 `6c40602` 的后端目录构建，仅覆盖已核对的三期改动。主审独立编写测试。已有真实模型样本和计费批次均不再运行。低成本窗口负责执行并保留日志。修复前复现基线包括第六组未提交修改。

- 按 `./mvnw -s /tmp/gudu3-offline.xml -o test -Dtest='DayFlowTest,DayPlannerTest'` 执行。首次 35 项中失败 10 项。增加两项对照后，完整基线 37 项通过 26、失败 11、错误 0、跳过 0。两次重叠不相加。日志为 `/tmp/gudu3-rev-before.log` 和 `/tmp/gudu3-rev-fullbefore.log`。
- 规划的 4 个失败覆盖模糊量词被相加、嵌入名称与空白绕过忌口、偏好慢菜挤占可行名额、大时长与跨餐保留。业务库的 7 个失败包括库存返回无效原件，空白单位、单位改名仍通过，备注改回、采购量改回、手工加项再删除，以及旧单被使用还可整单撤销。
- 首次修改后 156 项通过，含新增的同编号不同家庭、无保护依据、过期清理、旧预览恢复及旧版控制器回归。日志 `/tmp/gudu3-rev-after.log`。追加并发和改名回滚测试后按最终副本重新计数。

### 第七组最终验收

最终两个执行副本包含相同的 23 个三期后端差异文件（含第六组）。主审在执行前后逐字节比对，检查两处执行报告和各测试类的原始结果。其他正在进行的开发改动没有进入副本。两次执行均只用本地依赖。第二条命令仅用于一次性回环临时空库，依照[操作说明](operations.md)另设进程环境，禁止用于共享库。

```sh
./mvnw -s /tmp/gudu3-offline.xml -o test -Dtest='DayFlowTest,DayPlannerTest,DayPairTest,RecipeRouterTest,TaskMeterTest,RecipeAgentConfigurationTest,RouteTrialTest,ShoppingServiceTest,MenuServiceTest,ShoppingControllerTest,MenuControllerTest,TenantGuardTest,ArchitectureGuardTest,AlibabaStandardGuardTest,RecipeBudgetTest,RecipeAnswersTest,MealPlanDomainTest,AgentSwitchPolicyTest,MiniAiSwitchFlowTest'
./mvnw -s /tmp/gudu3-offline.xml -o test -Dtest=DayFlowTest
```

| 范围 | 结果 | 证据 |
|---|---|---|
| 相关后端离线回归 | 19 个测试类，158 通过，失败、错误、跳过均为 0 | `/tmp/gudu3-rev-final.log` |
| 本机临时 MySQL（关系数据库）8.4.13 | 同一业务流程另跑 33 项全部通过，失败、错误、跳过均为 0。V107 至 V110 在空库连续执行两次，实例已停止，临时目录和凭据已移除 | `/tmp/gudu3-rev-mysql.log` |
| 三策略配对回归 | 33 个场景各三组，99/99 通过，计入离线配对测试，单列明细。与第六组及首轮第零轮逐条对照，题号、组别、通过状态、工具、交接、角色、重试、模型调用与费用一致 | [本轮记录](evidence/consistency.csv)、[第六组](evidence/follow-up.csv)、[首轮](evidence/local.csv) |

R6 只返回混合查询中有效原件的本家档位，隐藏行的非法值不污染其他结果。D7、D10 拦截异写、内部空白和模糊合计，覆盖两道快菜、部分解、极大分钟数及用户指定菜。D8 复验了同编号改名后的原目标、版本和修订，允许重选，旧载荷缺证不提交。D9 复验原单与追加项独立、同值写入、改动后复原、编辑回滚、编辑持锁时发起撤销、保护行缺失或过期，以及跨家庭同编号。手工服务与实际映射器使用测试事务，开关装配另由上下文测试覆盖。

本轮不重排架构性能名次。单角色、固定分工、按需协作各 33 项通过，工具和交接分别为 65/0、102/69、69/36。没有新增真实模型请求、词元、费用或未结预占。二期独立组及三期真实合成选择器的历史统计不变。
