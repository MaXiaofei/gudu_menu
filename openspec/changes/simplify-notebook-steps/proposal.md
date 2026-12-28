## Why
上批 S03 在强制逐步引用处被拒。用户确认简化云端步骤，保留食材清单编号。
## What Changes
模型返回中文步骤字符串，允许预热、烧水等无食材操作。撤销逐步编号及覆盖校验。保留原页面提醒、草稿接口、选料、计费和安全边界。
## Capabilities
### New Capabilities
- `notebook-steps` 自然语言步骤
### Modified Capabilities
无正式规格。
## Impact
仅后端云创作协议和测试。正文夹带或遗漏食材由用户核对。风险和实测见设计与评审。
