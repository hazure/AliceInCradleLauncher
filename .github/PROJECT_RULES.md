# PROJECT_RULES.md — 项目规范

## 一、版本号

格式：`v[主].[次].[修订][字母]`（如 `v0.1.0a`）。`versionCode` 严格递增，禁止倒退。Agent 自主推演，无需等待指令。

- **Hotfix**：修 1~4 个小 Bug、调 UI/文案，无新功能 → `versionName` 不变，仅递增 `versionCode`。
- **Feature**：新增功能、累计修 Bug ≥5 个、局部重构 → 字母递增（`a→b→…→z`），同时改 `versionName` 与 `versionCode`。
- **Major**：架构重构、UI 大改、或字母已达 `z` → 字母重置 `a`、修订号 +1，同时改 `versionName` 与 `versionCode`。

**判据**：版本变更与上述三档触发条件匹配；改动仅限 `defaultConfig` 内 `versionName`/`versionCode` 取值。

## 二、分支与合并

采用“本地离线验证 + GitHub Actions 云端 CI”双轨，三分支权责隔离：

- **`nocheck_dev`**：默认开发基线与 PR 目标分支；仅部署 `pr-automation.yml`（自动标签、静态合规审查），禁含 `build.yml`。
- **`dev`**：部署 `pr-automation.yml` 与 `build.yml`；PR 须通过静态审查与云端 `./gradlew testDebugUnitTest assembleDebug`；合入后自动发 Pre-release。`nocheck_dev → dev` 须附实机截图/日志及本地 `assembleDebug --offline` 通过。
- **`main`**：部署两份 workflow；严禁自动合并，仅人工审核合入；合入后发正式 Release。`dev → main` 须经 ≥3 天实机运行无严重崩溃，且 `README.md` 与 `LICENSE`(MIT) 完整。
- **紧急回滚**：main 出现严重崩溃时切 `hotfix/xxx` 修复，直接 PR 合入 main 并同步 `dev`、`nocheck_dev`。

**合并口径**：Agent 一律**只建 PR、不执行自动合并**，合并决策权归人工审核；严禁直接 push 到受保护分支（`main`、`dev`、`nocheck_dev`）；严禁 Agent 自动将 PR 合入 `main`。