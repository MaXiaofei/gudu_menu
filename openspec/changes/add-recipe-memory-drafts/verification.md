# 第四期内部入口验收

## 边界和回退

- 基线 799c888。先核对第三期迁移序号，原隔离编号 V110 已顺延，合并后执行 V111、V112 后才可加载本版本。三张新表和租户白名单独立新增，合并时保留第三期的白名单行。即使开关关闭，注销清理和家庭失效事件仍依赖新表，不能先删表。
- 内部调用 RecipeNotebook，配置 gudu.recipe.notebook.enabled 默认关闭。仅在隔离验证时启用。回退时关闭并重启，复查读写拒绝、注销仍可清理、原草稿及旧助手可用。无外部接口或客户端。未启用线上服务。
- 请求号用不含业务内容的随机小写编号，按家庭、账号、记录类型唯一。新增相同请求返回初版，冲突或记录已变化则拒绝。修改和审批携带当前版本，冲突后重新读取。撤回和删除清除内容，不回写历史画像。个人记忆和家庭单独提交的副本分别删除。
- 成员离开（包括合并触发的离开）时清理其在该家庭的记忆和草稿；解散清理该家庭全部记录。转让清除已批准共享项，新主理人可处理待审项。遗忘仅针对新表，不删除历史做菜记录或其他成员的内容。无模型调用或私有信息外发。
- 创作仅有番茄炒蛋、凉拌黄瓜、清炒土豆丝三类本地规则。按食材名称核对有无，未核算余量。编辑和创建均为未验证，不能进入知识库。单项最多 256 个字符，每组最多 30 项。

## 证据

主审编写 RecipeNotebookTest，执行窗口只运行指定命令。首次缺少入口导致编译失败，不计行为验证。首次联验旧用例 17 通过，新用例 7 项建表错误。原因是隔离库索引名冲突，改为分表命名后 10 项通过，随后扩充权限和事件用例。

- M1：privacyAndVersions、pageAndFailureBoundaries、blockedPrivateCatalogItemAndInvalidRequestCannotPersist。
- M2、M3：separateFamilyCopyAndApproval、lostAuthorityAndRejection、onlyOneConcurrentDecision、withdrawalRacingApprovalCannotResurrect、invalidIdentitiesAndIndependentFamilyScopes。
- C1、C2：draftLifecycle、checkEditedIngredientsAndBounds、pageAndFailureBoundaries、blockedPrivateCatalogItemAndInvalidRequestCannotPersist。
- S1、清理：disabledAndAccountErasure、rollbackPartialErasureAndRetry、actualDefaultSwitchAndEventRegistration。
- 真实执行内存数据库兼容模式下的迁移两次、事务、查询、并发和回滚，使用简化的存量身份表。公共目录、档案归属查询和个性化开关为模拟依赖。源码基线没有 e2e-seed.sql，原工作树构建副本无新表引用，本次无旧列变更。未连真实业务库、未执行生产端到端、未验证完整客户端及第三期集成。

## 最终复验

在 menu-api 执行：

```sh
./mvnw test -Dtest=RecipeNotebookTest,TenantGuardTest,ArchitectureGuardTest,DishDraftServiceTest,AgentSuggestionsPreferenceTest,UserPreferenceAppServiceTest,AgentOrchestratorTest,AccountErasureStepsTest,FamilyAppServiceTest,FamilyRecipeConsentApiTest
```

主审逐类核对结果：新增 13、租户及架构 4、旧草稿 5、偏好及推荐 8、旧编排 12、注销 8、家庭与授权 14，共 64 项通过，失败、错误、跳过均为 0。原始报告在 menu-api/target/surefire-reports。检查新增入口无正文日志、无网络或模型客户端，目录仅调用公共查询。此结论范围是代码审查与本地测试，未做网络抓包。
