# 第四期集成验收

范围为用户确认的正式菜谱方案，见[操作与回退](operations.md)。主审设计、编写测试和复核证据，低成本执行窗口不改断言。未改三期评测数据、未发布。

## 离线与真实依赖

- A1：RecipeNotebookTest 在隔离库验证身份、开关、审批与删除。通过模拟请求进入真实控制器和业务服务，验证小程序来源、家庭编号、未确认拒绝与正常写入。模型、会员权限和部分目录依赖为模拟。小程序测试覆盖取消、切家、停用、网络错误和迟到响应。
- A2：三期按需路由处理本地偏好，云创作依次检查食材、生成和复核。关停重开、未授权、越权条件和重复任务拒绝。NotebookGenerationTest 验证结构化载荷、额度不足、发送前关停、预占、未知用量和无效响应。首轮守护发现跨模块直接访问单位映射器及全局计费查询未登记，已改用 DictService 并审查登记。初次离线适配器为空导致 5 个初始化错误，改成禁止第三期传输后 6 项复验通过。
- A3：NotebookDishIntegrationTest 使用真实公共目录映射、单位、家庭归属、DishService.saveFull、步骤与用量表、DishVectorService、RecipeWorker.changed 和 recipe_sync 登记；内容审查和权限服务为模拟。回执重放、事务回滚与恢复另在入口测试验证。原做菜和授权检索分别回归，未在真实小程序上走保存至做菜再检索的全程。
- 新增生产端到端拒绝用例，未执行生产测试。小程序真机渲染、真实家庭、线上开关和向量索引均未操作。首两批的内部模拟凭据未暴露给用户。

## 单次真实创作

唯一批号 notebook-eval-flash38-01，现有千问 3.8 快速版、固定合成公共食材黄瓜和食盐、清淡、凉拌、两人、十五分钟。预检后只执行一次 NotebookCloudTrial，禁止换库重跑。每次及本批上限 5,350,400 纳元，累计限额相同。输入 159，输出 77，各按 800 和 2700 纳元计，共 335,100 纳元（0.0003351 元）。无重试、无未知、未结预占零。隔离任务计量状态 ACTIVE 为任务未主动停止，费用以已结算明细及月账本为准。

返回清淡凉拌黄瓜，黄瓜 2 根、食盐 3 克，洗切及拌盐两步。核对仅含指定材料，未据此认定做过或验证通用生成质量。原始记录留在本机 menu-api/data/recipe-notebook/notebook-eval-flash38-01。后续离线反例复现步骤额外引入花生却未拒绝，已补对受支持食材及常见额外配料的核对，并离线重放本次合成输出。词表无法覆盖所有自然语言，仍需用户核对。

## 复验指令

在 menu-api 运行：
```sh
./mvnw test -Dtest=RecipeNotebookTest,MemoryAcceptanceTest,NotebookDishIntegrationTest,NotebookGenerationTest,TenantGuardTest,ArchitectureGuardTest,RecipeKnowledgeTest,RecipeBudgetTest,RecipeScopedCasesTest,DayFlowTest,DayPlannerTest,RecipeRouterTest,RecipeAgentConfigurationTest,TaskMeterTest,CookServiceTest,CookingRecordAppServiceTest,AgentOrchestratorTest,FamilyRecipeConsentApiTest,AccountErasureStepsTest,DishDraftServiceTest
```

在 menu-mini 运行：
```sh
npm run test -- test/api/notebook.spec.ts test/api/recipeConsent.spec.ts
npm run type-check
npm run build:mp-weixin
```

小程序两文件 4 项通过，类型检查和微信构建退出码均为零。构建有样式工具弃用、浏览器数据过期、请求与登录等模块循环分块警告。未执行真机测试。

最终后端离线 181 项通过，失败、错误、跳过均为零，另有一次真实评测通过。主审核对 /tmp/gudu4c-verified.log、/tmp/gudu4c-cloud.log、/tmp/gudu4c-mini-final.log、/tmp/gudu4c-build-final.log、/tmp/gudu4c-types.log 和本机评测账本。日志为临时文件。
