# BUILD.md — 构建规则

## 一、编译命令（按依赖状态区分）

| 场景 | 命令 | 是否 `--offline` |
|---|---|---|
| 无依赖变更，日常验证 | `./gradlew compileDebugKotlin` | 加 `--offline` |
| 有依赖增加/更新 | `./gradlew compileDebugKotlin` | 不加，联网拉取；落盘后回归离线 |
| 出 Debug 包（脱机包） | `./gradlew assembleDebug` | 加 `--offline` |
| 出 Release 包（联机包） | `./gradlew assembleRelease` | 不加 |

**判据**：是否离线由“依赖是否变更”与“产物类型”决定，与全量/增量无关。
**红线**：无依赖变更却联网编译，视为破坏本地缓存预热，不合格。

## 二、缓存保护

- **禁改构建脚本**：纯业务开发（写 UI、改逻辑）严禁动 `build.gradle.kts`、`gradle.properties`、`settings.gradle.kts`、`AndroidManifest.xml`。判据：`git diff` 中这些文件无改动。红线：非必要改动即不合格。
- **资源隔离**：改 UI 不碰 `res/`，避免 `mergeDebugResources` 全量重建。判据：`git diff --stat res/` 为空。红线：无关资源改动即不合格。
- **版本号改动范围**：仅允许改 `defaultConfig` 内 `versionName`/`versionCode` 的取值；禁增删键、禁改 `dependencies`/`plugins`/`signingConfig`/`buildTypes`/`android{}` 结构。版本号如何推演见 `PROJECT_RULES.md`。

## 三、绝对红线

- 禁 `cleanBuildCache`。
- 禁删除 `~/.cache/` 下任何内容。
- 禁 `--rerun-tasks`、`--no-build-cache`。
- 禁每次提交前 `clean`，除非依赖冲突无法解决。
- **判据**：命令历史与脚本中不出现上述操作。
- **违反后果**：若怀疑缓存错误，必须停下向用户汇报，由用户决定是否重建，Agent 不得自行清理。

## 四、反馈与产物

- **失败即停**：编译失败立即输出带行号的 Kotlin 错误日志；离线模式失败说明缺依赖或致命语法错误。
- **出包归档**：`.apk` 重命名为 `AICL_<任务编号>_<短哈希>_<版本号>.apk`，存入 `~/storage/shared/Documents/AICL_APKS/`。
- **CI 验收**：`dev` 与 `main` 分支 PR 及发版由 GitHub Actions `build.yml` 在线执行 `./gradlew testDebugUnitTest assembleDebug` 并自动发行 Release；本地严格按第一节规则编译，严禁破坏缓存。