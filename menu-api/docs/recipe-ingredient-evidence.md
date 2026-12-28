# 二期菜谱问答的食材与动作复核

当用户问“哪一步挤入柠檬汁”，原文只有“切开柠檬备用”和“挤入橙汁调味”时，问答必须说明没有找到依据。合法的步骤编号和当前版本无法证明食材与动作对应。

## 已验收的范围

[原文问答](../src/main/java/com/gudu/xsd/modules/dish/knowledge/RecipeQuestions.java)在核对步骤编号后，对每个候选执行[食材复核](../src/main/java/com/gudu/xsd/modules/dish/knowledge/RecipeIngredientEvidence.java)。一个选中步骤不符合要求时，整组不提供引用。复核不会新增模型请求，不补选步骤，不改变权限、版本和关停检查。

- 支持原有方言和异写的完整名称匹配。“西红柿”和“番茄”可以对应，“番茄酱”不能仅凭包含“番茄”而通过。营养归类不能充当同义证明。
- 仅在紧邻上文有唯一可解析对象时接受指代，当前句明确写出其他对象时以前述对象替代会被拒绝。
- 复合操作、条件和省略表达仍有误拒风险。没有结构化食材且动词未覆盖时，仍可能漏拦。该复核仅能否决部分错误选择。

## 本地复验

在后端目录运行以下命令，无需云端密钥。

```sh
./mvnw test -Dtest='Qwen*Test,Semantic*Test,RecipeAnswer*Test,RecipeQuestionsTest,RecipeSelectionTest,TenantGuardTest,ArchitectureGuardTest,RecipeEntity*Test,ToolArgNormalizeTest,IngredientNameNormalizerTest'
```

本次独立副本只有已验收的食材复核、合成样本和计分改动。140 项通过，无失败、错误或跳过。[历史八题回放](../src/test/java/com/gudu/xsd/modules/dish/knowledge/RecipeEntityReplayTest.java)保留原始选证 7/8 和关系判定 5/8，复核拦住一次错误引用，没有新增误拒。回放结果只代表这八题的本地保护效果。正式助手未切换，云端模型是否通过另行验收。

如需回退，撤回本次食材复核与共享别名变更，重复运行上述检查并确认原有权限、版本与引用校验仍然有效。不涉及数据库或生产开关变更。
