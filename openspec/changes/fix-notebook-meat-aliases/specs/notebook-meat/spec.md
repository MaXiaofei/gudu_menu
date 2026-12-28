## ADDED Requirements
### Requirement: 区分食材与切法
系统 MUST 根据明确肉类和食材清单识别切法，仍拦截额外配料。
#### Scenario: 切片或切丝
- **WHEN** 清单中的鸡胸肉或牛肉切片、切丝
- **THEN** 不因切法推断新增猪肉
#### Scenario: 未声明肉类
- **WHEN** 无肉清单加入肉片或鸡胸肉菜谱另加猪肉
- **THEN** 拒绝生成结果
### Requirement: 隔离补测
系统 MUST 限制新批次为原 S10 至 S20 且不重试。
#### Scenario: 协议或用量异常
- **WHEN** 发生异常、超限或关停
- **THEN** 停止并记录费用和未执行题

#### Scenario: 土豆表面淀粉
- **WHEN** 步骤明确洗去土豆表面的淀粉
- **THEN** 仅豁免这处去除描述，仍拒绝另加淀粉和其他额外食材
