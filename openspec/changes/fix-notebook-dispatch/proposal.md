## Why
组合副本关停恢复反例在预占提交后仍发送一次。旧响应格式也会让关停测试因解析错误误过。用户确认修复并按需重构。
## What Changes
四五期共享发送预算核验，任务提交后最后复查关停，未发原子取消；更新组合证据及新协议正反例。
## Capabilities
### New Capabilities
- `notebook-dispatch` 创作发送保护
### Modified Capabilities
无正式规格。
## Impact
第四期任务计量及创作，第五期预算复核和组合用例。高风险为未知扣款被误释放，验证不使用真实模型。
