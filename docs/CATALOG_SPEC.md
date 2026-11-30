# AICL `catalog.json` v2 规范标准 (`CATALOG_SPEC`)

## 1. 概述
本文档定义 AliceInCradle Launcher（AICL）资源清单 `catalog.json` 的 **v2 标准格式**，用于统一原版游戏、模组、驱动包、AICP、整合包与 Python 运行时的元数据描述、筛选检索、来源分流与完整性校验。

客户端解析器同时**向下兼容 v1 清单**，并对未知字段（`ignoreUnknownKeys`）和未知枚举值（`UNKNOWN` 回退并保留原始值展示）保持严格容错。

---

## 2. 顶层结构

```json
{
  "schemaVersion": 2,
  "updatedAt": "2026-12-01T00:00:00Z",
  "items": [
    {
      "id": "aic-win-latest",
      "name": "Alice In Cradle (Windows 版)",
      "version": "0.30i",
      "summary": "《Alice In Cradle》Windows 本体压缩包（通过内置浏览器或外部短码接力获取最新直链）。",
      "iconUrl": "",
      "category": "VANILLA_GAME",
      "channel": "STABLE",
      "sourceType": "OFFICIAL_WEB",
      "originType": "ORIGINAL",
      "license": "Proprietary",
      "author": "NanameHacha@Cicini",
      "releaseDate": "2026-11-30",
      "downloadUrl": "",
      "sourceUrl": "https://get.aliceincradle.dev/win/",
      "fileName": "AliceInCradle.7z",
      "sizeBytes": 0,
      "sizeLabel": "以远端实际包体为准",
      "sha256": "",
      "compatibleGameVersions": [],
      "tags": ["游戏本体", "稳定版"],
      "isCompatibleVersion": true,
      "isFeatured": true
    }
  ],
  "components": []
}
```

### 顶层字段说明

| 字段 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `schemaVersion` | `int` | 是 | 清单版本号，v2 固定为 `2` |
| `updatedAt` | `string` | 是 | ISO-8601 UTC/带时区时间戳，例如 `2026-12-01T00:00:00Z` |
| `items` | `array` | 是 | 资源条目数组（v1 兼容键名 `resources`） |
| `components` | `array` | 否 | 预留组件清单数组 |

---

## 3. 条目字段规范 (`items[]`)

### 3.1 基础标识
| 字段 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `id` | `string` | 是 | 全局唯一资源标识符（建议小写字母、数字、`-` / `_`） |
| `name` | `string` | 是 | 软件/资源显示名称（v1 兼容键名 `title`） |
| `version` | `string` | 是 | 软件版本号（如 `0.30i`、`3.10.14`） |
| `summary` | `string` | 否 | 简介说明（v1 兼容键名 `description`） |
| `iconUrl` | `string` | 否 | 图标 `http://`/`https://` 地址；为空或加载失败时客户端隐藏图标位，不渲染占位图 |

### 3.2 标准枚举字段

#### `category`（内容分类，必填）
| 枚举值 | 中文显示 | 落盘与安装路由 |
| --- | --- | --- |
| `MOD` | 模组 | 外部/应用 `Mods/mod/<id>` 目录（不覆盖游戏本体目录） |
| `DRIVER_PACK` | 驱动包 | `files/Components/driver_pack/<id>-<version>` |
| `AICP` | AICP | `Mods/aicp/<id>` 目录 |
| `VANILLA_GAME` | 原版游戏 | 外部私有目录 `files/Games/<Version>-AliceInCradle` |
| `MODPACK` | 整合包 | 外部私有目录 `files/Games/<Version>-AliceInCradle` |
| `PYTHON` | Python | `files/Components/python/<id>-<version>` |

#### `channel`（版本通道，必填；v1 兼容键名 `versionChannel` / `stability`）
| 枚举值 | 中文显示 | 说明 |
| --- | --- | --- |
| `STABLE` | 稳定版 | 稳定发布版本 |
| `BETA` | 测试版 | 预览/测试构建 |

#### `sourceType`（软件来源，必填）
| 枚举值 | 中文显示 | 下载路由策略 |
| --- | --- | --- |
| `NETDISK` | 网盘 | 直链下载（若有效）或引导跳转 `sourceUrl` 网盘提取页 |
| `OFFICIAL_WEB` | 官方网页 | 优先走应用内捕获引擎（GeckoView / 外部短码接力） |
| `MIRROR_WEB` | 镜像网页 | 优先直链流式下载（支持重试与魔数/哈希校验） |
| `GITHUB` | GitHub | 优先直链流式下载 |
| `GITEE` | Gitee | 优先直链流式下载 |

配套字段：`downloadUrl`（直接下载地址，可选）、`sourceUrl`（来源发布页，可选）。

#### `originType`（创作属性，必填）
| 枚举值 | 中文显示 | 说明 |
| --- | --- | --- |
| `ORIGINAL` | 自创 | 原创或官方自发布 |
| `REPOST` | 转载 | 转载资源，建议配合 `originalUrl` / `repostNote` 标注原作者与出处 |

### 3.3 版权与元信息
| 字段 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `license` | `string` | 是 | 软件版权协议（如 `MIT`、`Apache-2.0`、`GPL-3.0`、`Proprietary`、`All Rights Reserved`） |
| `author` | `string` | 是 | 软件作者 |
| `releaseDate` | `string` | 是 | 发布日期，ISO-8601 格式（如 `2026-11-30`） |
| `sha256` | `string` | 否 | 包体 SHA-256（64 位十六进制，客户端用于完整性校验；v1 兼容 `expectedSha256`） |
| `sizeBytes` | `number` | 否 | 包体字节数 |
| `sizeLabel` | `string` | 否 | 可读大小文案 |
| `fileName` | `string` | 否 | 期望文件名 |
| `compatibleGameVersions` | `string[]` | 否 | 兼容游戏版本列表 |
| `tags` | `string[]` | 否 | 扩展标签 |
| `originalUrl` | `string` | 否 | 转载原出处 URL |
| `repostNote` | `string` | 否 | 转载备注 |

---

## 4. 校验工具
仓库提供 [validate_catalog.py](file:///data/data/com.termux/files/home/aicl/scripts/validate_catalog.py) 用于验证 `catalog.json` 是否符合 v2 规范：

```bash
python3 scripts/validate_catalog.py catalog.json
```
