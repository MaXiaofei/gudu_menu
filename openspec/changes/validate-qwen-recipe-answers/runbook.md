# 千问菜谱选证隔离试验

> 当前费用约定以仓库助手指令为准。用户已委托助手管理本项目隔离评测费用。以下历史章节要求单独授权的地方，仍需为每个新批次生成独立预检摘要、费用上限和一次执行标记，无需逐次征询用户。旧批次不可恢复，不扩大外发范围。

## 联合验证

新入口只存在于测试目录。先运行下一节的离线测试，再按历史章节的方式取得测试类路径。仅执行以下预检，无需凭据。

```sh
java -cp "$trial_classpath" com.gudu.xsd.modules.dish.knowledge.QwenJointCommand --plan
```

核对[联合验证记录](joint-validation.md)的清单摘要和预算。独立付费授权须绑定本次清单、一次性运行编号、金额和北京区。付费流程按登记、开发、验收依次领取，授权有效期 30 分钟。开发组两条路径都须全对，返回通过后才允许领取验收。切勿把凭据写入命令或报告。

在后端工作目录下创建 `data/qwen-joint/STOP` 文件可停止后续发送。已发送的请求照常结算。阶段中断、未知用量或执行失败均禁止重试。保留同目录授权标记、账本和阶段报告，不清库重开。旧批次无法授权新协议。

## 当前重排与单次语义判断的本地复验

新增[合法编号错引对照](rerank-validation.md)，通过本地脚本提供分数和问答响应，无需密钥或真实账单。下方命令要求本机已缓存构建依赖。重排测试覆盖阈值、原文引用、权限、预算、开关、重启去重、超时和已知用量。

在仓库根目录运行以下命令。只查看本次测试成功后生成的文件，核对[验证记录](semantic-validation.md)。脚本预设了模型返回，不能用来计算模型准确率。

```sh
cd menu-api
./mvnw -o test -Dtest='Qwen*Test,Semantic*Test,RecipeAnswer*Test,RecipeQuestionsTest,RecipeSelectionTest,RecipeAction*Test,TenantGuardTest,ArchitectureGuardTest' &&
  cat target/recipe-rerank-replay.txt target/recipe-semantic-replay.txt target/recipe-answer-replay.txt
```

## 历史选证试验（冻结）

以下计划命令和批次指纹只用于复核旧版。新协议没有付费执行入口。

2026-12-22 的开发与验收批次均已执行，[验收未通过](cloud-validation.md)。后续[离线修复](action-validation.md)保留原始成绩。当前仅可离线复核。保留原始账本及授权标记，不可复用剩余额度或清库重跑。

## 本地复验

以下命令从仓库根目录开始，在同一个终端执行。默认预检无须密钥、不打开付费账本，也不发起网络请求。测试使用隔离目录与模拟应答。

```sh
cd menu-api
./mvnw test -Dtest='Qwen*Test,RecipeAnswer*Test,RecipeQuestionsTest,RecipeSelectionTest,RecipeActionContextTest,RecipeActionClausesTest'
trial_classpath=$(python3 - <<'PY'
import pathlib, xml.etree.ElementTree as ET
report = pathlib.Path('target/surefire-reports/TEST-com.gudu.xsd.modules.dish.knowledge.QwenTrialCommandTest.xml')
print(ET.parse(report).find('.//property[@name="java.class.path"]').attrib['value'])
PY
)
java -cp "$trial_classpath" com.gudu.xsd.modules.dish.knowledge.QwenTrialCommand --plan
```

在同一终端单独运行下列离线效果检查，不读凭据和费用账本。当前使用第九轮 32 条冻结样本和第八轮相同输入的实际引用编号。零误放、原有正确引用无退化且漏答严格减少才通过。[第九轮](chain-validation.md)实际返回 1，两版均拒答全部样本。历史结果见[第五轮](context-validation.md)、[第六轮](phrasing-validation.md)和[第七轮](scope-validation.md)。云端验收保持关闭。

```sh
java -cp "$trial_classpath" com.gudu.xsd.modules.dish.knowledge.QwenActionBlindTest
```

对照[冻结样本](../../../menu-api/src/test/java/com/gudu/xsd/modules/dish/knowledge/QwenAnswerCases.java)与[验收记录](verification.md)中的摘要。每批只有一次运行机会。更换题目、期望、模板、地域、模型或费用规则后，先重做预检与评审。禁止把测试进程的模拟回复作为实测成绩。

## 真实批次的操作边界

仅在用户另行批准外发范围和费用、本地复验通过、确认百炼北京区模型可用和价格未上涨后，才可进行真实试验。请先查[模型定价](https://help.aliyun.com/zh/model-studio/qwen3-7-flash)和[调用协议](https://help.aliyun.com/zh/model-studio/compatibility-of-openai-with-dashscope)。计价假设、样本数和预算详见[设计](design.md)。

1. 实际传输只在测试命令进程内装配。仅把根目录本地配置中的 `DASHSCOPE_API_KEY`（百炼密钥）注入该进程，不在参数、终端历史或测试日志中传递。用 `GUDU_QWEN_TRIAL_ID`（本次授权唯一编号）、`GUDU_QWEN_TRIAL_SHA256`（确认后的完整预检摘要）、`GUDU_QWEN_TRIAL_MAX_NANO`（两批总上限，固定 10000000 纳元）绑定同一授权。编号采用标准小写通用唯一标识符。
2. 逐次将上述命令最后一个参数改为 `--prepare`（登记授权）、`--dev`（开发组）。登记只在本地预留运行资格，有效期 30 分钟。开发组须同时满足两道题均通过、零未决费用、范围有效。复查后方可运行 `--holdout`（验收组）。不得自动重试。任何停机、失败、凭证过期或结果丢失都必须先核对费用和批次记录。
3. 命令只使用当前后端目录中 `data/qwen-trial/`（隔离账本目录）下的本地持久数据库。该目录由仓库忽略，不属于工时数据。授权标记与数据库分开保存，数据库残缺时禁止重建、换目录或换编号重发。仅在专用独立账本上运行，不连接生产。试验内的月额度固定为本次 0.01 元子额度，不能作为全部环境合计支出的证明。
4. 中断试验可在该目录创建空文件 `STOP`（停止标记）。下次检查阻止继续发送或发布，供应商已收到的请求无法撤回。手工核对未决费用前不移除标记。隔离执行器读的是试验库开关，未连接生产后台。正式应用没有真实选证调用路径。
5. 仅查看本地开发、验收报告的步骤编号、计数、费用和延迟。未发送释放预留，已发且用量可信则结算，超时或用量不可信保留预占，阻止继续运行。回退时停用该独立命令，保留费用证据，不删除表或切换现有助手。

## 适用限制

实际请求仅包含合成动作、局部编号和合成步骤。真实问题、家庭、图片、成员、历史记录均不得使用。原文位置可由程序核验，语义正确性仍须与独立预期核对。8 道验收题不能代表用户问题的总体准确率。无对照收益时优先保留本地规则。

## 首题复现

先执行本页的后端离线测试并取得测试类路径。下列命令只检查原基线第一题，不读凭据或创建授权目录。

```sh
java -cp "$trial_classpath" com.gudu.xsd.modules.dish.knowledge.QwenProbe --plan
```

核对 632 字节和[单题诊断记录](probe-validation.md)中的请求摘要。独立授权仅适用一次北京区千问生成，不可由联合批次的剩余金额抵扣。诊断使用后端工作目录下的 `data/qwen-probe-m01`。执行前出现 `STOP` 文件、已有授权标记或账本时必须拒绝。保留脱敏结果和账本，不得删除后重发。若用量未知，以预占为风险上限，不能当作已结算费用。

## 新旧指令同题对照

完成本页离线回归并取得测试类路径后，可零外发预检。

```sh
java -cp "$trial_classpath" com.gudu.xsd.modules.dish.knowledge.QwenPromptComparison --plan
```

核对[清单与门槛](prompt-comparison.md)。付费执行必须另行明确授权，仅限冻结样本与金额。隔离目录为后端工作目录下的 `data/qwen-prompt-compare`。目录内的 `STOP` 文件可阻断后续请求。授权标记只能创建一次。逐次写入隔离库，最终脱敏汇总在同目录的 `result.json`。如进程异常退出，先只读核对隔离账本，不清库或重新领用。

## 候选版独立验收（已执行）

本次授权已用，禁止重跑。后端测试类路径准备方式同上。以下命令只读预检，不装配真实传输。

```sh
java -cp "$trial_classpath" com.gudu.xsd.modules.dish.knowledge.QwenPromptComparison --holdout-plan
```

核对[独立验收结果](candidate-holdout.md)。保留后端工作目录下 `data/qwen-candidate-holdout` 的标记、账本和脱敏报告。原对照记录仍在不同目录。离线回归中的误拒测试验证失败判定，不证明真实模型通过。

## 冲突范围专项复验

完成本页离线回归、设置测试类路径后运行只读预检。检查[新旧题分组及门槛](scope-validation.md)。

```sh
java -cp "$trial_classpath" com.gudu.xsd.modules.dish.knowledge.QwenPromptComparison --scope-plan
```

仅限专门授权的北京区合成短文本。独立账本位于后端工作目录下的 `data/qwen-scope-check`。目录内的 `STOP` 文件阻断后续发送。执行过程中逐次记录脱敏结果，任何中断均保留已用标记和预占，禁止清库或重发。

## 逐步证据诊断

本轮两个方案均已执行并停止。以下命令仅核对冻结计划，无需凭据。

```sh
java -cp "$trial_classpath" com.gudu.xsd.modules.dish.knowledge.QwenPromptComparison --steps-plan
```

确认清单对应[逐步证据复验](scope-validation.md)，最多 16 次、4505600 纳元。后端目录 `data/qwen-step-check` 保存独立标记、隔离账本和脱敏报告。保留原记录，不重跑。

## 食材对应关系复验

按[食材复核记录](entity-validation.md)运行离线测试。使用上轮已脱敏的逐步标签，不复跑已使用的云端批次。首先确认原始引用、关系和既有费用记录不变，再查看错引拦截与误拒。需要回退时停止装配隔离语义选择器，原有步号与用量查询不依赖该选择器。

## 一次选证的对象与条件核对

本轮使用 [Q15 清单](tasks.md#20-单次选证与独立验收)。沿用食材复核章节的后端离线测试，确认新版本的两组引用门槛、冲突门槛、独立目录、旧摘要拒绝、额度和异常预占均通过。只运行下列预检不读取密钥，不创建账本。

```sh
java -cp "$trial_classpath" com.gudu.xsd.modules.dish.knowledge.QwenPromptComparison --aligned-plan
```

本轮摘要 `9a6b16463c3ad9a564b304d7d9f77695d8ae5aee97cd43594b6e7a25dec94b97`，共 16 题，最大请求 784 字节，另留 128 字节余量。按现有计费参数，每题最多预留 281600 纳元，每组 2252800 纳元，总共 4505600 纳元。原八题引用全对且两题冲突正确才进入独立组。两组均以原始标签判分。执行参数使用独立前缀 `GUDU_ALIGNED_`，冻结摘要、最高预留、一次性编号三项缺一不可。

仅使用测试目录入口。工作目录为后端项目，创建 `data/qwen-aligned-check/STOP` 可阻断后续请求。保留同目录的授权标记、隔离账本和逐题报告。用量不明保留整笔预占，已使用的批次禁止清库复跑。不得从模拟测试推出真实结论。

## 结构化逐步判定

测试目录的新版固定每行一个标签，结构只允许一个必填数组。预检不读凭据、不发请求。在后端目录使用现有测试类路径。

```sh
java -cp "$trial_classpath" com.gudu.xsd.modules.dish.knowledge.QwenPromptComparison --strict-plan
```

[本轮记录](strict-validation.md)列出摘要和计量。执行使用独立的授权前缀 `GUDU_STRICT_`，原清单不能授权。单次领取后不得清理标记或重试。新建 `data/qwen-strict-check/STOP` 可阻断后续发送。异常时保留报告及账本，核对已发、已结算和未结预留。实测异常不切换旧协议补分，服务端继续验证标签和已知用量。

## 正反原文取证

仅在后端测试目录使用固定的合成清单。先做无凭据预检，检查两个版本和历史摘要。

```sh
java -cp "$trial_classpath" com.gudu.xsd.modules.dish.knowledge.QwenPromptComparison --quotes-plan
```

执行参数为 `--quotes`，只接受两份冻结摘要 `GUDU_QUOTES_SHA256`、`GUDU_CONTRAST_SHA256`，两个不同的一次性批次号 `GUDU_QUOTES_ID`、`GUDU_CONTRAST_ID` 和总费用上限 `GUDU_QUOTES_MAX_NANO=6758400`。凭据仅由本机注入，禁止粘贴到命令行或报告中。每次最多预留 281600 纳元，两组各八题。只有首版首组全数正常结算且语义未通过，才会在同进程执行后备版。没有单独启动后备版的命令。

主目录为 `data/qwen-quotes-check`，后备版放在其下的 `alternate`。各自有一次性标记、隔离账本和逐题报告。主目录的 `STOP` 对两版均有效。关停或异常后保留现场，不清库重跑。使用后备版时，命令最终输出只对应后备版，核算总调用与费用必须汇总两个目录。判分依据各自报告中的原始编号和冲突识别情况，不得合并取优。

## 固定原文判定

预检使用测试目录命令，原文与本题局部编号唯一对应。不得复用已停止批次的目录或编号。

```sh
java -cp "$trial_classpath" com.gudu.xsd.modules.dish.knowledge.QwenPromptComparison --fixed-plan
```

执行使用 `--fixed`，只读取本版本的 `GUDU_FIXED_SHA256`、`GUDU_FIXED_ID`、`GUDU_FIXED_MAX_NANO=4505600` 和本地注入的供应商凭据。先核对前批已停止且只发送一次。当轮总费用和调用次数还需包含前批。新账本位于 `data/qwen-fixed-check`，创建同目录 `STOP` 停止后续发送。独立组仅在回归过关后发送。保留未通过或中断的记录，不重新领取。

## 同句约束与三组验收

只使用隔离后端测试类路径。下列预检不读取密钥、不发送、不写入账本。

```sh
java -cp "$trial_classpath" com.gudu.xsd.modules.dish.knowledge.QwenPromptComparison --constraint-plan
```

摘要为 `2db1d413790d5684b6340c2098cc5e741e1781e17f8123defaf50b0581936aff`，最大请求 894 字节。实测只使用 `--constraint`、本机注入凭据、`GUDU_CONSTRAINT_SHA256`、一次性 `GUDU_CONSTRAINT_ID` 和 `GUDU_CONSTRAINT_MAX_NANO=6758400`。每题一次，关停文件为 `data/qwen-constraint-check/STOP`，不得删除领取记录、复用授权或补发。原两组在语义账本按 M05 至 M20 对账，独立组报告 M21 至 M28 依次对应独立验收账本 H01 至 H08，按请求摘要复核。

逐题分别查看原始引用、冲突、保护后结果和误拒。模型错引且保护后拒答仍算原始失败。每组都需完整通过才能继续。命令正常退出不等于验证通过，必须核对报告中的状态、题数和费用。中断后如有未知用量必须保留预占。

## 不同器具的局部要求

在后端目录使用隔离测试类路径执行只读预检，不传凭据。

```sh
java -cp "$trial_classpath" com.gudu.xsd.modules.dish.knowledge.QwenPromptComparison --vessel-plan
```

冻结摘要 `36cab0b7dab9c57a2710b79040dfdb00e47baa49c2898230cc98e06aba59c7f1`。操作入口 `--vessel` 使用本机注入的凭据、独立摘要 `GUDU_VESSEL_SHA256`、一次性编号 `GUDU_VESSEL_ID` 及累计费用硬上限 `GUDU_VESSEL_MAX_NANO=6758400`。新目录 `data/qwen-vessel-check` 内的 `STOP` 阻止后续调用。领取后不得清库或补发。三组各八题，前两组沿用原语义题号，最后八题在独立验收账本按 H01 至 H08 对应 M21 至 M28。报告须逐题检查原始引用、保护后编号、冲突、误拒、用量及中断状态，未发的题不计分。离线归并不得参与原始成绩。

## 单独的时序核对

仅用于定位器具批次中观察到的时序问题，不是独立验收入口。只读预检命令如下。

```sh
java -cp "$trial_classpath" com.gudu.xsd.modules.dish.knowledge.QwenPromptComparison --timing-plan
```

摘要 `70321acf460f5eaa6d4fc063e9ae1cc6d45759c3aff04c4729f65a984ed3f58f`，请求最长 879 字节。执行入口 `--timing`，使用本地注入凭据、本批摘要 `GUDU_TIMING_SHA256`、新编号 `GUDU_TIMING_ID`、六次总限额 `GUDU_TIMING_MAX_NANO=1689600`。前批必须在第二组停止、已结清十六笔，且原报告和账本相同。前批和本批任一目录的 `STOP` 都阻止后续调用。新账本目录为 `data/qwen-timing-check`，M17、M19 沿用原题号，T01 至 T04 在该库按 M01 至 M04 核对。不得补发、覆盖报告、合并前批成绩或启用新独立题。

## 同期正反核对与四组联验

在后端目录只读预检，不传凭据。先核对下列命令在两个新进程中的结果。

```sh
java -cp "$trial_classpath" com.gudu.xsd.modules.dish.knowledge.QwenPromptComparison --opposition-plan
```

冻结摘要 `c472fcb5778e7ac048a97c46003e5e76e58bedeb933e894de00bc79938e925bc`，最长请求 894 字节。仅用于隔离合成评测。执行入口 `--opposition` 读取本机注入的凭据、同一摘要 `GUDU_OPPOSITION_SHA256`、一次性编号 `GUDU_OPPOSITION_ID` 和限额 `GUDU_OPPOSITION_MAX_NANO=7884800`。整批只领一次，目录为 `data/qwen-opposition-check`。设置该目录的 `STOP` 停止后续请求，保留账本和领取标记。不得重试、换号、删库或回填旧批成绩。

按 T01 至 T04、M05 至 M12、M13 至 M20、M21 至 M28 的顺序检查，累计最多 4、12、20、28 次。前三组使用语义账本 M01 至 M20，最后一组使用独立账本 H01 至 H08。核对每笔状态、原始选择、冲突、保护后结果和两类用量。未知费用保留预占，组内协议异常立即停止。引用或冲突未达标则本组结束后停止。只有四组全过且账本一致才算通过，不据此开启应用入口。用过的独立题不能再当新独立题。

## 逐句正反与动宾复验

复用前版四组顺序、原始判分、关停与对账要求。只读命令如下。

```sh
java -cp "$trial_classpath" com.gudu.xsd.modules.dish.knowledge.QwenPromptComparison --literal-plan
```

摘要 `5da48cfb8880d3fb6ccb7938df308f45daa5e7cc152cf479dead66d19c9918c3`，最长请求 894 字节。先确认前批 12 笔已结共 444800 纳元、未结为零。两批累计上限 8329600 纳元。新版本执行入口 `--literal`，仅使用本地注入凭据、`GUDU_LITERAL_SHA256`、一次性 `GUDU_LITERAL_ID` 和 `GUDU_LITERAL_MAX_NANO=7884800`。新目录 `data/qwen-literal-check` 与前批目录内任一 `STOP` 均阻止继续请求。只读复查各组题数与结果，逐条按原文顺序核对冲突的两种标签，不能只看是否给出空引用。禁止重复执行、补发和切换线上功能。

## 明确动作及其否定

在后端目录复查冻结清单。预检不发送任何请求。

```sh
java -cp "$trial_classpath" com.gudu.xsd.modules.dish.knowledge.QwenPromptComparison --polarity-plan
```

冻结摘要 `e186ff29927fef6337331412e5a06c0d7132bc33111efd587f1dfb169428edcb`，最长请求 894 字节。执行入口 `--polarity`，仅本地注入凭据、`GUDU_POLARITY_SHA256`、一次性 `GUDU_POLARITY_ID` 和 `GUDU_POLARITY_MAX_NANO=7727200`。执行前核对前两批分别已结 444800、157600 纳元且无预留。累计上限 8329600 纳元。确认旧目录无停用标志，本版新目录为 `data/qwen-polarity-check`，与上版目录任一 `STOP` 均会停止继续发送。四组账本映射、阶段检查及停止规则同[首次联验](#同期正反核对与四组联验)，一次性凭据不得复用。

## 按局部编号判定

在后端目录核对只读清单。验证编号版时不能将数据交给按原文解码的旧协议。

```sh
java -cp "$trial_classpath" com.gudu.xsd.modules.dish.knowledge.QwenPromptComparison --numbered-plan
```

冻结摘要 `4ca3de6eedad67037c91fa1a5bf17cbb5dfb75c85888a54c5b261a8a277a0292`，最大请求 830 字节。运行入口 `--numbered`，只使用本机注入凭据、`GUDU_NUMBERED_SHA256`、一次性编号 `GUDU_NUMBERED_ID` 与 `GUDU_NUMBERED_MAX_NANO=6939200`。先确认历史三批全部结清共 1390400 纳元，合计上限 8329600 纳元。新目录 `data/qwen-numbered-check` 和前批目录任一 `STOP` 均能阻止后续调用。分组和费用核对沿用[首次联验](#同期正反核对与四组联验)。收到的属性顺序不参与判分。任何键或标签错误均立即停批，不重试。

## 编号与时间方向

只读预检用 `QwenPromptComparison --range-plan`，冻结摘要 `5d11fac9270adb34fc3feffe2619c86dc543225b48af07ed5aaebd2f7453f082`，最大请求 830 字节。执行入口 `--range`，仅本地注入凭据、`GUDU_RANGE_SHA256`、一次性编号 `GUDU_RANGE_ID`、`GUDU_RANGE_MAX_NANO=6772400`。前四批已结 1557200 纳元，合计限额 8329600 纳元。新目录 `data/qwen-range-check` 及上版目录任一 `STOP` 停止后续调用。首次联验四组停批条件和逐笔核对要求不变，任何已领批次均不得再执行。

## 当前选证模型和同题对照

二期隔离选证以千问 3.8 快速版为当前模型。默认命令仅预检，与显式指定 `--flash38-plan` 等效。历史 `--plan` 仍复现原有 3.7 清单。应用启动和日常测试不会发起外部请求。

```sh
java -cp "$trial_classpath" com.gudu.xsd.modules.dish.knowledge.QwenPromptComparison
```

摘要 `43e107efa8781a42cae43d8a9f9ea91f5b4551645e374766d7e53b161a0d58bb`，最长请求 894 字节。执行入口 `--flash38` 只读本机秘密配置、一次性 `GUDU_FLASH38_ID`、新摘要 `GUDU_FLASH38_SHA256` 及 `GUDU_FLASH38_MAX_NANO=30195200`。先核对全部历史账本。每次预留 1078400 纳元。最多 28 次，连同此前 45 次已结的 1761100 纳元，累计最多 31956300 纳元。两个版本不共用额度和领取标记。原模型不可作为回退。

按[首次联验](#同期正反核对与四组联验)的四组顺序、题号映射和停止条件执行。按 Q26 的指令与新模型逐题核验。目录 `data/qwen-flash38-check` 与 `data/qwen-range-check` 中任一 `STOP` 均可停用。保留账本、结果和领取凭据，不重发已领批次。计量明细应为北京区 3.8 快速版，输入与输出单价分别为 800、2700 纳元，扣费须按原笔核验。不能确定用量时保留预占。只凭进程退出码不能判定语义验收是否通过。

## 逐句核对动作与食材

与 Q29 相同的千问 3.8 快速版、四组题、返回结构和验收门槛。预检用 `--action38-plan`。摘要 `c2b358cfb7276f4dbfb69f6f06842b4d8fc255f2e9ea028e751b9bb1b56ad171`，最长请求 894 字节。新批为 `--action38`，只接受独立编号 `GUDU_ACTION38_ID`、摘要 `GUDU_ACTION38_SHA256` 和 `GUDU_ACTION38_MAX_NANO=27551200`。已使用的凭据不可重发。先核对 Q29 及之前的 65 笔已结清、合计 4405100 纳元，未结或无法核实即停。本批限额从累计上限 31956300 纳元扣除前述费用得到，扣除预留后不足则不再发题。目录 `data/qwen-action38-check`、`data/qwen-flash38-check` 均可用 `STOP` 关停。回放不可更改原始标签。逐题核对合成原文、真实冲突和拒答原因。

## 显式提取所加物

第四组在执行前为未见题，已在本批使用，只能回归。本轮最后一版预检为 `--object38-plan`，摘要 `6d75da9ddaa45d3328c098ea098f3ee8eb2643fd4c8e606a9f46257f8d7e2df0`，最长请求 894 字节。固定动作和所加物均从原提问截取。执行参数 `--object38`，只接受一次性 `GUDU_OBJECT38_ID`、新摘要 `GUDU_OBJECT38_SHA256`、`GUDU_OBJECT38_MAX_NANO=26015000`。先核对前 77 笔 5941300 纳元，累计上限 31956300 纳元不变。目录 `data/qwen-object38-check`、`data/qwen-action38-check` 可通过 `STOP` 关停。其他限制按上一节执行。执行后保留首次领取标记，不重复运行。
