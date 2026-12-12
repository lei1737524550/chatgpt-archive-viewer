# ChatGPT Archive Viewer

![Version](https://img.shields.io/badge/Version-1.1.0-2563EB?style=flat-square)
![Android](https://img.shields.io/badge/Android-7.0%2B-3DDC84?style=flat-square&logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-2.1.20-7F52FF?style=flat-square&logo=kotlin&logoColor=white)
![Material](https://img.shields.io/badge/Material-3%20Expressive-6750A4?style=flat-square)
![Offline](https://img.shields.io/badge/Offline-100%25-16A34A?style=flat-square)
![Storage](https://img.shields.io/badge/Storage-Local-16A34A?style=flat-square)
![Network](https://img.shields.io/badge/Network%20Permission-None-16A34A?style=flat-square)
![Telemetry](https://img.shields.io/badge/Telemetry-None-16A34A?style=flat-square)

A native Android application for browsing, searching, inspecting, and exporting ChatGPT conversation archives, designed with Material 3 Expressive for phones and tablets.

Import official ChatGPT export ZIP archives or `conversations*.json` files directly through the Android system file picker.

**100% offline. No account required. No network permissions. No telemetry.** All imported conversation data is processed and stored locally on your device. Opening an external link is optional and requires explicit confirmation.

[简体中文文档](#chinese)

## Features

- Import official ZIP and JSON exports, multiple files, or directories; manage independent data sources.
- Restore conversation trees, switch historical branches, and inspect original JSON nodes and message metadata.
- Search titles and message content across sources and branches; filter by model, role, date, source, or favorites.
- Collapse individual messages, code blocks, or entire conversation turns.
- Render Markdown, GFM tables, strikethrough, code, blockquotes, and common LaTeX expressions offline.
- Browse archived attachments, view images with pinch-to-zoom, and export original files.
- Export conversations as Markdown, TXT, or JSON; restore selected branches and reading positions.
- English and Simplified Chinese localization, adaptive layouts, light and dark themes, and dynamic colors on supported Android versions.

## Getting Started

1. On first launch, select **Choose Files** or **Choose Folder**. Multiple files can be selected. Folders are scanned recursively for matching JSON and ZIP files; unrelated ZIP files may also be attempted. Importing the original export ZIP directly is recommended.
2. Open **Browse Conversations** using the navigation drawer on phones or the persistent sidebar on larger screens. The folder icon opens source management.
3. Select a conversation. Tap a message avatar to inspect metadata and the original node, or tap the conversation title to view creation and update timestamps and available source versions.
4. Open **Conversation Actions** to switch branches, display auxiliary records, expand or collapse messages, and export the complete conversation. User message actions also support collapsing an entire conversation turn.
5. Search titles and message content. Filter by model, role, date, source, or favorites. Results can navigate directly to the matching branch and message. Dates use the device's local time zone, and the end date is inclusive.
6. Reading settings support System Default, English, and Simplified Chinese. Language changes apply immediately; character thresholds apply when saved. The default automatic collapse threshold is 2,400 Unicode code points. Code blocks collapse independently. Reading positions survive application restarts and device reboots.
7. Select a ZIP entry in source management to inspect conversation partitions, binary files, auxiliary data, and original files. **Browse All Attachments** filters by filename or archive path. Unassociated resources can also be exported.
8. Tap a thumbnail for a fullscreen preview with pinch-to-zoom. **Export Original File** saves the original bytes through the system file picker. Citations with explicit URLs can show source details; opening an external browser requires further confirmation.

## Updating

Install the new APK over the existing application without uninstalling it. Android requires an identical application ID and compatible signing certificates. APKs signed with a different key cannot replace the distributed build.

Uninstalling the application deletes its private copies. Always retain your original export archives.

Database schema version 1 migrates to version 2, preserving original JSON copies, favorites, selected branches, reading positions, and collapse thresholds. Conversations imported from JSON alone require the corresponding ZIP to access archived media. If multiple sources contain the same conversation ID, tap the conversation title to select the ZIP-backed version.

## Source Structure

Kotlin files are located in `app/src/main/java/dev/cain/archive/` unless otherwise specified.

| Path | Responsibility |
| --- | --- |
| `JsonFile.kt` | UTF-8 byte ranges, streaming structural scanning, chunk decoding, original content retrieval |
| `PackageReader.kt` | SAF staging, ZIP directory validation, streaming extraction, CRC, SHA-256, file signature detection |
| `Relations.kt` | Auxiliary export fields, attachments, citation relationships |
| `ComponentText.kt`, `DisplayPieces.kt` | Component scanning, citation numbering, media ordering, deduplication |
| `Media.kt` | Thumbnail caching, fullscreen gestures, link confirmation, resource browsing and export |
| `Words.kt`, `res/values`, `res/values-zh` | Localization, strings, quantity and regional formatting |
| `ArchiveFormat.kt` | Export field adaptation, text extraction, parent-child relationships, branch restoration |
| `Store.kt` | SQLite, FTS4, atomic imports, source management, search, three export formats |
| `ArchiveModel.kt` | SAF, background coroutines, progress, cancellation, reading state, clipboard |
| `MainActivity.kt`, `ArchiveFonts.kt` | Entry point, Material 3 Expressive theme, adaptive navigation, fonts |
| `Reader.kt`, `Sheets.kt`, `RichText.kt` | Chat UI, metadata panels, JSON tree, Markdown, offline mathematical typesetting |
| `app/src/main/res` | Material Symbols Rounded, icons, fonts, restricted clipboard file paths |
| `app/src/test`, `app/src/androidTest` | Generated-data JVM tests and SQLite instrumentation tests |
| `gradle/wrapper`, `gradlew`, `gradlew.bat` | Complete Gradle Wrapper |
| `licenses` | Third-party notices and licenses |

## Build Requirements

| Component | Version |
| --- | --- |
| JDK | 17 |
| Gradle | 8.10.2 |
| Android Gradle Plugin | 8.7.3 |
| Kotlin | 2.1.20 |
| Compile SDK | 36 |
| Build Tools | 35.0.0 |
| Minimum SDK | 24 (Android 7.0) |
| Target SDK | 35 |

Initial dependency synchronization requires access to Google Maven, Maven Central, and Gradle distribution servers. **The compiled application runs entirely offline.**

Extract the project, open the directory containing `settings.gradle` in Android Studio, select JDK 17, and complete Gradle Sync. Alternatively, run:

```bash
./gradlew assembleDebug
./gradlew testDebugUnitTest
./gradlew connectedDebugAndroidTest
./gradlew assembleRelease
```

On Windows, replace `./gradlew` with `gradlew.bat`. Instrumentation tests require a running emulator or a connected device.

The debug APK is generated at `app/build/outputs/apk/debug/app-debug.apk`. Release builds produce an unsigned APK; use Android Studio's **Generate Signed App Bundle or APK** to sign it. Distributed APKs use a separate signing key, which is not included in the source project.

## Architecture and Performance

### Import and Storage

Files are copied in chunks into application-private storage before JSON validation and indexing. Each source is committed in an independent transaction. ZIP inputs selected through the Storage Access Framework (SAF) are staged locally, their central directory is validated, and entries are extracted using generated private filenames. Supported conversation partitions, original media, and auxiliary files are retained; the temporary ZIP is deleted after extraction.

Cancellation, parsing failures, or insufficient storage roll back the current source. Previously completed sources remain available.

Original UTF-8 byte copies are retained for JSON inspection and export. Message text is stored in SQLite in chunks; message lists retrieve only IDs, previews, roles, lengths, and offsets. Importing, searching, metadata retrieval, and Markdown parsing run in the background.

### Conversation Trees

The active path is reconstructed by following `parent` references from `current_node` to the root and reversing the sequence. Branches can be reconstructed even when `children` is absent. Alternative leaves are available in the branch selector. If the current node is missing, a reachable leaf is used as a fallback. Traversal detects cycles.

### Source Management

Each conversation ID occupies one list position. The source with the newest update timestamp is preferred; ties favor the most recently imported version. Tap the conversation title to inspect other versions. Full-text search covers sources and branches and selects the version containing the match.

ZIP archives with identical hashes are skipped. When content at an existing document URI changes, its local copy is replaced atomically. During updates, indexes are migrated for partitions whose paths, hashes, partition counts, and indexed conversation counts satisfy the reuse conditions. Other partitions are reindexed.

### Full-Text Search

Chinese, English, and punctuation use continuous substring matching. Queries of at least three UTF-16 code units use an FTS4 trigram candidate index followed by original-text verification. Shorter queries use direct scanning. Each segment retains 256 UTF-16 code units from the previous segment to support cross-segment matches. Each search term is limited to 256 UTF-16 code units.

### Large Content Handling

| Safeguard | Limit |
| --- | ---: |
| Segmented message reading | Over 15,000 characters |
| JSON tree page size | 90 rows |
| JSON nesting depth | 256 levels |

Bulk expansion renders the current page on demand.

### Conversation Export

Markdown and TXT include the selected source's active path and other branches, with node IDs and parent node IDs. JSON export copies the entire conversation object byte-for-byte from the selected source, preserving unknown fields and all branches.

## Rendering, Media, and Privacy

### Rendering and Metadata

Message timestamps follow the device's local time zone. Model identifiers, recorded durations, citations, and attachments are taken from actual export fields. Missing information is displayed as **Not Recorded**. Separately exported reasoning summaries appear in auxiliary records.

CommonMark, GFM tables, strikethrough, code, blockquotes, and common LaTeX expressions are supported. Mathematics is typeset on-device. Unsupported expressions display their original source, and unsupported components retain readable text where available. Markdown structures crossing reading-segment boundaries may render discontinuously; complete content remains available for copying or export.

### Offline Media

Attachments are isolated by source. Resources are resolved using explicitly recorded IDs, asset pointers, and export mappings. Missing or ambiguous matches are reported. Remote images and links are not fetched by the application. Original attachments, including unassociated resources, can be exported independently.

### Typography and Appearance

Android 10 and later use bundled Roboto and Noto Sans SC fonts; Android 7–9 use system sans-serif and CJK fallback fonts. Android 12 and later support system dynamic colors; older versions use built-in light and dark schemes.

### Privacy and Security

- No network connection or ChatGPT account required for local archive browsing.
- No network or shared storage permissions required; file access uses the system picker.
- No telemetry or conversation content logging.
- Imported data and indexes remain in the Android application sandbox; system automatic backup is disabled.
- Messages and code are displayed, not executed.
- External URLs are handed to an external browser only after explicit confirmation.

### Clipboard

Content smaller than 128 KiB is copied as plain text. Larger content is provided as complete UTF-8 text through a read-only content URI; the receiving app must support URI-based paste. Temporary clipboard files remain in private cache storage. Files older than one day are cleaned up during subsequent copy operations.

## Documentation

| Document | Description |
| --- | --- |
| [CHANGELOG.md](CHANGELOG.md) | Version history |
| [TEST_REPORT.md](TEST_REPORT.md) | Test coverage and validation scope |
| [LIMITATIONS.md](LIMITATIONS.md) | Protection limits and unverified scenarios |

## Disclaimer

ChatGPT Archive Viewer is an independent third-party application, not affiliated with, endorsed by, or officially maintained by OpenAI. ChatGPT export files are supplied by the user and processed locally.

## Author

Developed by [Cain](https://github.com/lei1737524550).

<a id="chinese"></a>
<details>
<summary>简体中文文档</summary>

## ChatGPT Archive Viewer 1.1.0 · 对话档案

一款采用 Material 3 Expressive 设计语言的原生 Android 应用，面向手机和平板，用于浏览、检索、检查和导出 ChatGPT 历史对话档案。

支持通过系统文件选择器导入 ChatGPT 官方导出的 ZIP 或 `conversations*.json` 文件。

**完全离线运行，无需登录，无网络访问权限，无遥测。** 导入的对话数据均在设备本地处理和存储。外部链接仅在用户确认后交给外部浏览器。

### 核心功能

- 导入官方 ZIP 和 JSON 导出文件，支持多文件、多文件夹及独立数据来源管理。
- 还原对话树和历史分支，查看原始 JSON 节点及消息元数据。
- 跨来源、跨分支搜索标题和正文，按模型、角色、日期、来源或收藏筛选。
- 折叠消息、代码块及整轮问答。
- 离线渲染 Markdown、GFM 表格、删除线、代码、引用及常用 LaTeX 数学表达式。
- 浏览离线附件、全屏缩放图片、导出原始文件。
- 支持 Markdown、TXT、JSON 会话导出，恢复选定分支和阅读位置。
- 简体中文与 English 界面，自适应布局、深浅色主题及受支持系统的动态取色。

### 使用方法

1. 首次打开时选择“选择文件”或“选择文件夹”。文件可多选，文件夹会递归查找名称匹配的 JSON 和 ZIP。文件夹若含其他 ZIP 也会尝试导入，建议直接选中导出包。
2. 打开“浏览会话”。手机从左侧抽屉进入，宽屏直接使用左栏。抽屉右上角的文件夹图标管理已导入来源。
3. 点击会话进入阅读。点击头像查看消息和原始节点。点击会话标题查看创建、更新时间和来源版本。
4. 在“会话操作”中切换分支、显示辅助记录、统一展开或折叠、导出完整会话。用户消息的“消息操作”还可以折叠整轮问答。
5. 搜索支持标题和正文。通过筛选按钮选择模型、角色、日期、来源或收藏。正文结果可直接定位到所在分支和消息。日期使用设备本地时区，结束日期包含当天。
6. “阅读设置”支持跟随系统、简体中文、English，点选语言立即生效，字符阈值在保存时生效。默认自动折叠阈值为 2,400 个 Unicode 码点。代码块单独折叠。设备重启或应用进程退出后，可继续上次阅读。
7. 在数据来源中点 ZIP 行，查看分卷数、二进制文件数、辅助数据和原始文件。点“浏览全部附件”按文件名或压缩包路径过滤，即使未能归属到消息的资源也可以导出。
8. 消息中的缩略图可点开全屏并双指缩放。点“导出原文件”通过系统文件选择器保存原始字节。引用有明确 URL 才能点开来源详情。只有再次确认才交给外部浏览器。

### 覆盖升级

请保留原应用，直接安装同签名版本。Android 仅允许相同应用 ID 和兼容签名的覆盖安装。更换签名自行构建的 APK 无法覆盖交付版。应用私有副本会在卸载时删除，请始终保留导出原件。

数据库从版本 1 迁移到 2，原 JSON 副本、收藏、选定分支、阅读位置和阈值沿用。原本只导入过 JSON 的会话需要再导入对应 ZIP 才有离线媒体。如有同 ID 的多个来源，点击会话标题可切换到 ZIP 版本。

### 源码结构

Kotlin 源码位于 `app/src/main/java/dev/cain/archive/`，另有注明的路径除外。

| 路径 | 内容 |
| --- | --- |
| `JsonFile.kt` | UTF-8 字节区间、流式结构扫描、逐块解码和原文读取 |
| `PackageReader.kt` | SAF 暂存、ZIP 目录校验、流式解压、CRC、SHA-256、文件签名识别 |
| `Relations.kt` | 辅助文件字段读取、消息附件与引用关系 |
| `ComponentText.kt`、`DisplayPieces.kt` | 组件扫描、引用编号、媒体顺序和去重 |
| `Media.kt` | 缩略图缓存、全屏手势、外部链接确认、资源浏览与导出 |
| `Words.kt`、`res/values`、`res/values-zh` | 语言、字符串、数量格式和地区格式 |
| `ArchiveFormat.kt` | 导出字段适配、正文提取、父子关系和分支还原 |
| `Store.kt` | SQLite、FTS4、原子导入、来源管理、检索和三种导出 |
| `ArchiveModel.kt` | SAF、后台协程、进度、取消、阅读状态、复制 |
| `MainActivity.kt`、`ArchiveFonts.kt` | 入口、Material 3 Expressive 主题、自适应导航、字体 |
| `Reader.kt`、`Sheets.kt`、`RichText.kt` | 聊天界面、元数据面板、JSON 树、Markdown、离线数学排版 |
| `app/src/main/res` | Material Symbols Rounded、应用图标、字体及受限剪贴板文件路径 |
| `app/src/test`、`app/src/androidTest` | 生成数据的 JVM 测试与 SQLite 设备端测试 |
| `gradle/wrapper`、`gradlew`、`gradlew.bat` | 完整的 Gradle Wrapper |
| `licenses` | 第三方组件说明及许可证 |

### 构建

| 项目 | 版本 |
| --- | --- |
| JDK | 17 |
| Gradle | 8.10.2 |
| Android Gradle Plugin | 8.7.3 |
| Kotlin | 2.1.20 |
| Compile SDK | 36 |
| Build Tools | 35.0.0 |
| Minimum SDK | 24（Android 7.0） |
| Target SDK | 35 |

首次同步需要访问 Google Maven、Maven Central 和 Gradle 分发站点。**已构建的应用可完全离线运行。**

解压后在 Android Studio 中打开包含 `settings.gradle` 的目录，选择 JDK 17，完成 Gradle Sync。也可以在同一目录执行：

```bash
./gradlew assembleDebug
./gradlew testDebugUnitTest
./gradlew connectedDebugAndroidTest
./gradlew assembleRelease
```

Windows 将命令里的 `./gradlew` 替换为 `gradlew.bat`。设备测试需要已启动的模拟器或已连接的设备。Debug APK 位于 `app/build/outputs/apk/debug/app-debug.apk`。Release 构建产出未签名 APK，可以通过 Android Studio 的 Generate Signed App Bundle or APK 选择自己的密钥签名。交付 APK 使用独立签名，签名私钥不包含在工程中。

### 数据与性能

#### 导入与存储

导入先按块复制到应用私有目录，再校验 JSON 并建立索引。每个来源独立提交事务。ZIP 的 SAF 输入先落盘，校验中央目录后以生成的私有文件名逐项解包。保留支持的分卷、原始媒体及辅助文件，完成解包即删除临时 ZIP。

取消、解析错误或空间不足时回滚当前来源。批量导入中已经完成的来源继续保留。

原始文件的 UTF-8 字节副本用于 JSON 查看和导出。正文按块保存到 SQLite，消息目录只读 ID、预览、角色、长度和偏移。导入、检索、元数据读取及 Markdown 解析在后台运行。

#### 分支还原

当前路径从 `current_node` 沿 `parent` 回溯到根节点，再反转。节点即使没有 `children` 数组也能构建分支。可在分支选择器查看其他叶节点。缺失当前节点时使用可到达的叶节点降级，追溯时检测环。

#### 来源管理

同一会话 ID 只占一个会话列表位置。默认选择更新时间较新的来源，相同时选择后导入的版本。点击会话标题可以逐个查看来源版本。全文搜索跨来源、跨分支处理，选择包含匹配内容的版本。

相同哈希的 ZIP 会跳过。同一文档 URI 的内容变化时原子替换其副本。更新来源时，路径、分卷哈希、分卷数量和已索引会话数符合复用条件的部分直接迁移索引。其余分卷重新建立索引。

#### 全文检索

中文、英文及标点使用对应的连续子串匹配。三个及以上 UTF-16 单元的关键词先通过 FTS4 三元组候选索引，再核对原文。更短的查询直接扫描。每段保留 256 个单元的前段尾部用于跨段匹配。单个检索词上限 256 个 UTF-16 单元。

#### 大体积内容处理

| 保护措施 | 上限 |
| --- | ---: |
| 单条消息分段阅读 | 超过 15,000 字符 |
| JSON 树分页 | 每页 90 行 |
| JSON 嵌套深度 | 256 层 |

批量展开仍在当前页内按需渲染。

#### 会话导出

Markdown/TXT 导出包含所选来源的当前有效路径和其他分支，附节点 ID 与父节点 ID。JSON 导出逐字节复制所选来源中的整个会话对象，保留未知字段和所有分支。

### 显示、媒体与隐私

#### 内容渲染与元数据

消息时刻按设备时区显示。模型、耗时、引用和附件取自导出的实际字段。缺失显示“未记录”。独立导出的推理摘要显示在辅助记录中。

支持 CommonMark、GFM 表格与删除线、代码、引用和常用 LaTeX 数学表达式。数学排版在本机运行。未支持的公式显示源文，组件保留可读正文。超长消息跨阅读段切开 Markdown 结构时，局部排版可能不连续，完整内容可复制或导出。

#### 离线媒体

附件按来源隔离。程序先找消息中明确记录的 ID、资源指针及导出映射。如果对应文件缺失或多个候选冲突则显示缺失提示。远程图片和链接不会由应用抓取。原始附件可独立导出，包括未归属消息的资源。

#### 字体与主题

Android 10 及以上使用随包提供的 Roboto 与 Noto Sans SC。Android 7–9 使用系统无衬线及 CJK 回退字体。Android 12 及以上使用系统动态色，较旧系统使用内置浅色、深色方案。

#### 隐私保护

- 本地档案浏览无需网络连接或 ChatGPT 账户。
- 无需网络或共享存储权限，通过系统文件选择器访问文件。
- 无聊天正文日志或遥测。
- 私有副本与索引保存在 Android 应用沙盒，关闭系统自动备份。
- 消息和代码只用于显示，不会执行。
- 外部 URL 仅在用户明确确认后交给外部浏览器。

#### 剪贴板

小于 128 KiB 的复制内容写入文本剪贴板。更大内容通过只读内容 URI 复制完整 UTF-8 文本，接收应用需支持 URI 粘贴。剪贴板文件位于私有缓存中，下次复制时清理超过一天的旧文件。

### 项目文档

| 文档 | 内容 |
| --- | --- |
| [CHANGELOG.md](CHANGELOG.md) | 更新记录 |
| [TEST_REPORT.md](TEST_REPORT.md) | 测试及验收范围 |
| [LIMITATIONS.md](LIMITATIONS.md) | 保护上限与未验证项 |

### 免责声明

本项目为独立第三方应用，与 OpenAI 无关联，未获其背书，也不由其官方维护。ChatGPT 导出文件由用户自行提供，并在设备本地处理。

### 作者

由 [Cain](https://github.com/lei1737524550) 开发。

</details>
