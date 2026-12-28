## Context
复现依据见 audit-recipe-notebook/review.md 和原失败用例。
## Goals / Non-Goals
仅修复上述行为，不扩大外发和家庭共享范围。
## Decisions
事务最终锁读开关与关停记录，避免慢审核先锁写入开关。草稿内保存服务端食材快照，避免额外表及清理。请求失败清屏。按来源判重。提示和步骤校验同步。
## Risks / Trade-offs
旧草稿需编辑确认。网络异常也会清屏。词表无法识别所有自然语言表达。
