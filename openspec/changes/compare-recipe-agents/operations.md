# 三期隔离验证与回退

## 范围与依赖

保持原单体启动方式。后端 `gudu.recipe.day-agent` 没有配置时不装配三期编排入口。显式启用仅用于受控内部装配，当前没有新增外部接口，不触发生产迁移。真实千问选择器只由隔离测试工具提供传输。正式菜谱查证、库存和单日规划均无自动付费路径。

在临时业务库核对既有家庭、成员、菜谱、字典、余量、食集、采购、开关日志与原计费表。既有计费库沿用 V102、V105 等现有迁移。新增 [V107](../../../menu-api/sql/V107__recipe_task.sql) 任务及尝试、[V108](../../../menu-api/sql/V108__recipe_day_action.sql) 动作及清单版本、[V109](../../../menu-api/sql/V109__recipe_route_eval.sql) 合成批次及冻结明细，均使用缺表时创建的模式。三期内部研发旧快照的表结构发生过变化，须用新空库验证。旧评测账本只读留存，不把重复执行建表当作已有列升级。版本号以最终合入时的迁移序列为准。

## 离线复验

在后端目录使用仓库包装器。业务层、规划、路由与计费使用合成数据，不依赖用户家庭和真实供应商。

```sh
./mvnw test -Dtest='DayFlowTest,DayPlannerTest,DayPairTest,RecipeAgentConfigurationTest,RecipeRouterTest,TaskMeterTest,RouteTrialTest,ArchitectureGuardTest,TenantGuardTest,AlibabaStandardGuardTest'
./mvnw test -Dtest=DayPairTest -Dgudu.day.performance=true
```

资源轮在同一进程运行一轮首次遍历和三轮热态遍历，明细写入 `target/day-pairs.csv`。不可向配对测试提供外部库。单独的 DayFlowTest 可通过进程参数 `GUDU_DAY_TEST_URL`、`GUDU_DAY_LOCAL_PASS` 指向专用回环地址的临时空库，使用脚本限定的库名与临时用户，严禁复用共享数据库。测试只建立最小合成表，不能代替生产全量迁移演练。

## 异常处置

1. 命中越权、错引、硬限制失守、重复写入、异常预占、回执丢失或异常资源增长时，先停新编排。现有小程序总控、助手项及涉及的排餐开关任一关闭应拦截对应链路。按现有开关服务变更并保留关闭日志。恢复启用不能使旧预览重新有效。下一次内部部署去掉三期开关配置，保留原助手、手工食集、手工采购和原周餐程。
2. 隔离批次以 `menu-api/data/recipe-agent-compare/STOP` 为本地停止标记。出现未知用量、协议错误、授权变化或停用时终止。已发且已知的用量按原月份、原模型费率结算，未知用量保留占用，先按供应商记录核对。核对 `recipe_route_run`、`recipe_route_attempt`、`recipe_charge` 与 `recipe_month`。禁止清账、删标记后补跑、换批重试同一题或切备用供应商。
3. 确认响应丢失时以原身份、操作号、修订查询状态，或使用原确认键重读。未确认的操作允许取消。已提交按原回执定位，五分钟内且仍有权限、开关有效并且数据未被使用时才可凭原短效票据撤销。冲突保留原有对象，交由业务方手工核对。过期清理不删幂等编号和计费记录，不批量回滚业务数据。
4. 恢复前核对没有未处理的未知费用、没有新的重复明细、原有手工业务仍正常。重新运行故障与并发测试，重新生成预览并重新确认。本次无线上启停、推送或发布授权。
