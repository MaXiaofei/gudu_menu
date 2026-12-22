# 关停与恢复验收清单

下表记录改造前的入口和复验标准。[本地验证记录](verification.md)区分了实际运行结果、构建检查和仍需真机验证的项目。

| 路径 | 改造前情况 | 关停时应观察到的结果 |
|---|---|---|
| [运营后台功能开关](../../../menu-admin/src/views/feature-switch/Index.vue) | 现有操作会重写六项 | 要求关停原因。重开时原本独立停用的拍照等子项仍关闭。二次点击或保存失败不能报成功 |
| [开关状态](../../../menu-mini/src/utils/featureSwitch.ts) | 只消费四类，刷新失败可能沿用已开启值 | 保存旧开放缓存再断网启动，不出现可触发入口。恢复在线后重读。前台收到关停或刷新失败时保守隐藏 |
| [底栏配置](../../../menu-mini/src/pages.json)、[主题同步](../../../menu-mini/src/utils/theme.ts) | 关闭时换成推荐图标和文字 | 菜谱、食集、我家余量三项均可点，没有咕嘟、推荐占位和空白位置。切换主题后选中态正确 |
| [助手首页](../../../menu-mini/src/pages/agent/Index.vue)、[会话](../../../menu-mini/src/pkg-agent/Chat.vue)、[语音](../../../menu-mini/src/pkg-agent/Voice.vue) | 有快捷提问、相机、录音、输入、历史会话和结果卡片 | 旧链接、历史页、重试及已打开输入区均无法发起请求。已发回复不继续渲染 |
| [跟做](../../../menu-mini/src/pkg-ai/CookMode.vue) | 普通跟做和提问混合 | 保留跟做步骤，移除提问和关联引导。已打开提问区停止交互 |
| [我家余量](../../../menu-mini/src/pages/pantry/List.vue)、[拍照](../../../menu-mini/src/pkg-ai/Scan.vue)、[识别结果](../../../menu-mini/src/pkg-ai/ScanResult.vue) | 浮动拍照按钮与识别页分开 | 无拍照识别、重试、旧结果触发点，手工录入可用 |
| [食集](../../../menu-mini/src/pages/menu/List.vue)、[营养](../../../menu-mini/src/pkg-ai/Nutrition.vue)、[一周餐程](../../../menu-mini/src/pkg-ai/WeekPlan.vue) | 食集及营养报告都能进入餐程 | 隐藏生成与换入餐程，普通食集及原有营养报告可读 |
| [个人设置](../../../menu-mini/src/pages/profile/Settings.vue)、[成员](../../../menu-mini/src/pages/member/Index.vue)、[家庭管理](../../../menu-mini/src/pkg-family/Index.vue) | 设置存在固定助手提示，成员已有敏感信息撤回 | 移除助手引导，保留隐私撤回。甲户凭证不能用于乙户，未授权或已撤回不显示开启入口 |
| [服务端开关](../../../menu-api/src/main/java/com/gudu/xsd/modules/featureswitch/application/FeatureSwitchAppService.java)、[模型路由](../../../menu-api/src/main/java/com/gudu/xsd/modules/ai/gateway/application/ModelGateway.java) | 控制器前置检查和模型实际发送分离 | 首次调用、排队、重试、切换提供方和结果交付分别覆盖。六项包括无微信端入口的营养估算和发帖帮写。独立内容审核另测 |
| [菜谱向量](../../../menu-api/src/main/java/com/gudu/xsd/modules/dish/knowledge/CloudVectors.java)、[授权接口](../../../menu-api/src/main/java/com/gudu/xsd/modules/family/interfaces/FamilyRecipeConsentController.java) | 菜谱链路独立校验助手许可，授权确认仅核验身份和告知 | 不新增扣费、重试或发布，恢复后不重复扣费。旧确认不可绕开关停，撤销和清理不依赖模型开关 |

## 组合取证

1. 选两个家庭、一个主理人及一个普通成员，单独停用拍照。保留开关初值，记录模拟供应商计数、页面上的可见项和当前家庭版本。
2. 打开告知再取消，核对零写入。明确确认、续期、重复点击、换家、凭证过期分别复查实际状态。不在报告记录凭证。
3. 同时准备正在对话的客户端、离线旧缓存客户端和旧链接直达场景。关停后核对新发送次数、迟到结果、手工录入、按家庭撤销和切换权限。
4. 恢复总控后核对拍照仍关闭，已撤回家庭仍未授权。核对客户端没有自动发送上次问题。原始数据、应用权限与计费开关不得随之恢复。
