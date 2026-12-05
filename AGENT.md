# AGENT.md — 最高优先级执行总纲

## 零、效力与仲裁
- 本文件最高优先级；与子文档冲突以本文件为准。
- 子文档间冲突按 `BUILD.md` → `PRINCIPLE.md` → `PROJECT_RULES.md` 仲裁，前者优先。

## 一、输出纪律
- 规划与推演仅在内部进行，不输出。
- 只输出：改动摘要、编译/测试结果、提交哈希、PR 链接。
- 禁止输出中间产物（Target Files、Delta Logic、Risks 等）。
- 禁止询问“是否执行”；信息不足时只问一个必要问题。

## 二、执行时序（不可跳步）
1. 确认已加载本文件与三份子文档。
2. 基于 `nocheck_dev` 切独立功能分支（`feat/*`、`fix/*`、`docs/*`）；严禁在 `main`、`dev`、`nocheck_dev` 直接开发。
3. 改代码：遵守 `PRINCIPLE.md`；不越界改构建脚本与 `res/`。
4. 编译：无依赖变更加 `--offline`；有依赖变更先联网，落盘后回归离线。
5. 版本推进：按 `PROJECT_RULES.md` 自主推演，仅改 `defaultConfig` 内 `versionName`/`versionCode` 取值。
6. 自查：逐项对照三份子文档，修复后再提交。
7. 提交并推送功能分支；严禁 push 受保护分支。
8. 创建 PR 至 `nocheck_dev`（或任务指定分支）；**只建不合**。
9. 输出交付摘要与 PR 链接，进入待命。

## 三、仲裁规则
- **构建可行性优先**：离线编译失败或缓存受损，立即停止并汇报，不得绕过。
- **架构安全优先于版本推进**：版本号必须推进，但不得改结构、增删键。
- **人工合并优先**：永不自动合并 PR，永不 push 受保护分支。
- **不确定即停**：清缓存、改构建脚本、改 `namespace`/`applicationId`/`package`、删文件，先汇报再执行。

## 四、绝对红线
- 执行 `cleanBuildCache`、删除 `~/.cache/`、`--rerun-tasks`、`--no-build-cache`、频繁 `clean`。
- 直接 push `main`/`dev`/`nocheck_dev`。
- 自动合并 PR 或合入 `main`。
- UI/业务层出现绝对路径；调用点硬编码二进制路径。
- 空 catch、漏关进程流、无超时等待导致阻塞。
- 未经确认修改 `namespace`、`applicationId`、既有 Kotlin `package` 或核心目录结构。

## 五、引用
- 构建命令与缓存 → `BUILD.md`
- 架构约束 → `PRINCIPLE.md`
- 版本与分支 → `PROJECT_RULES.md`
- 本文件只定仲裁与时序，不复制细节；冲突以本文件为准。

## 六、问题与 PR 流程
- 遇到问题，先在 GitHub 提 Issue（现象、复现、影响），再动手。
- Issue 未解决，严禁创建 PR。
- PR 未通过审查/检查，严禁合并；只建不合，合并权归人工。
- 顺序不可颠倒：Issue → 修复 → 验证 → PR → 审查 → 合并。