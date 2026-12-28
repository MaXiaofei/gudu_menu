## ADDED Requirements
### Requirement: 保存关停
系统 MUST 中止事务，不新增菜谱及回执。
#### Scenario: 保存关停校验
- **WHEN** 审核中关闭写入或关闭后恢复
- **THEN** 中止事务，不新增菜谱及回执

### Requirement: 食材身份
系统 MUST 阻止保存并提示重新确认。
#### Scenario: 食材身份校验
- **WHEN** 目录编号、名称变化或旧草稿缺少绑定
- **THEN** 阻止保存并提示重新确认

### Requirement: 权限撤回
系统 MUST 清除受限内容和权限，重新读取前禁止操作。
#### Scenario: 权限撤回校验
- **WHEN** 操作或翻页遭拒
- **THEN** 清除受限内容和权限，重新读取前禁止操作

### Requirement: 个人判重
系统 MUST 仍允许个人确认，家庭撤回不删除个人记录。
#### Scenario: 个人判重校验
- **WHEN** 只有家庭有同一记忆
- **THEN** 仍允许个人确认，家庭撤回不删除个人记录

### Requirement: 基础用水
系统 MUST 允许基础清水，未选择的油盐糖和汤底仍拒绝。
#### Scenario: 基础用水校验
- **WHEN** 步骤含清水
- **THEN** 允许基础清水，未选择的油盐糖和汤底仍拒绝
