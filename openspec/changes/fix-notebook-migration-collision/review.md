合并前后检查发现第 110 号有两份文件，直接套用第四期租户测试补丁也发生冲突。已核对保留双边登记。仅修复集成阻塞，未改变业务规则，测试由主审编写，低成本窗口仅执行。

第四期分支已从 799c888 快进至 d66bf10，原未跟踪路径清单核对一致。两份未发布脚本按原顺序顺延，三期脚本未改动。全仓历史序号 43、45、50 另有同号脚本，不在本次 110–112 的修复范围。当前源树缺少 e2e-seed.sql，原构建副本不引用新增表，本轮无列变化。

复验在 menu-api 执行 `./mvnw test -Dtest=RecipeNotebookTest,MemoryAcceptanceTest,TenantGuardTest,DayFlowTest,DayPlannerTest,RecipeAgentConfigurationTest,RecipeRouterTest,TaskMeterTest`。99 项通过，无失败、错误及跳过。隔离库先建 V110 写入撤销记录，再两次执行 V111 和 V112，旧任务编号保持。临时原始日志 /tmp/gudu4-merge.log。本地验证完成，不代表剩余新功能或生产验证。
