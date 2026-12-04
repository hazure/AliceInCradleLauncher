# PRINCIPLE.md — 架构约束

## 一、绝对路径隔离

- **约束**：UI 层与业务层严禁出现 `/data/data/...`、`/home/...`、`/storage/...` 等绝对路径。应用私有数据必须用 `context.filesDir` 或 `context.cacheDir` 管理。
- **判据**：审查 `MainActivity.kt` 及 Compose 视图层，无上述字面量路径。
- **红线**：UI/业务层出现绝对路径即不合格。

## 二、动态探针与注入

- **约束**：底层依赖（`python3`、`proot`、`wine` 等）的路径解析必须封装在 `EnvironmentProbe` 或 `ProcessBridge` 中。探测顺序：① `System.getenv("PATH")` → ② 扫描标准候选目录（如 Termux 的 `/data/data/com.termux/files/usr/bin`）→ ③ 均未命中返回未就绪状态。调用点只能接收探测层返回的 `Path` 对象。
- **判据**：调用点代码中不得出现二进制文件名或路径字面量，只能引用探针返回结果。
- **红线**：调用点硬编码路径或文件名即不合格。

## 三、状态机与 UI 降级

- **约束**：定义 `EnvironmentStatus` 枚举，至少含 `READY`、`MISSING_PYTHON`、`MISSING_WINE`、`PERMISSION_DENIED`。探针遇缺失、权限拒绝时不得抛出未捕获异常。状态经 `StateFlow` 或回调推送至 UI；UI 在非 `READY` 时执行优雅降级（禁用启动按钮、Snackbar 指引文案）。
- **判据**：所有探针失败路径返回状态枚举而非抛出；UI 对每个非 `READY` 状态有对应降级表现。
- **红线**：因探针异常导致 App 闪退，或 UI 未处理非 `READY` 状态即不合格。

## 四、进程生命周期与资源防护

- **约束**：所有 `ProcessBuilder` 或 `Runtime.exec()` 调用必须包裹 `try-catch`，捕获 `IOException` 与 `SecurityException`；禁止空 catch，须 `Log.e` 或向上层回传错误状态。显式关闭 `getInputStream()` 与 `getErrorStream()`（优先 `use {}`）；必要时用 `process.waitFor(timeout, TimeUnit)` 防死锁。
- **判据**：每个 exec 调用点有 catch 且有日志/状态回传；输入流与错误流均有 `use {}` 或显式关闭。
- **红线**：空 catch、漏关流、无超时等待导致阻塞即不合格。