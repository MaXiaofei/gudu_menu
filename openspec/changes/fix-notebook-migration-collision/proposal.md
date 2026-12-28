## Why

用户要求在三期完成后接续第四期。同步 d66bf10 后三期撤销保护和四期笔记本均占用第 110 号，迁移工具按版本选择时会冲突。

## What Changes

- 保留三期所有版本号，将仅用于隔离测试、未发布的四期建表顺延至 111、112，修正引用、检查入口和租户守护。不改表结构、权限、业务或界面。

## Capabilities

### New Capabilities
- `notebook-migrations`: 合并两期的唯一迁移序列。

### Modified Capabilities
无。

## Impact

独立修复，中风险。检查重复版本、已有表重跑、两期相关后端测试。人工约半人日。
