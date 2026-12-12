# ChatGPT Archive Viewer 1.1.0 · 对话档案

原生 Android 离线浏览器。通过系统文件选择器导入 ChatGPT 官方导出的 ZIP 或 conversations*.json，在手机或平板上阅读分支对话、检索正文、检查原始字段并导出会话。

## 使用

1. 首次打开时选择“选择文件”或“选择文件夹”。文件可多选，文件夹会递归查找名称匹配的 JSON 和 ZIP。文件夹若含其他 ZIP 也会尝试导入，建议直接选中导出包。
2. 打开“浏览会话”。手机从左侧抽屉进入，宽屏直接使用左栏。抽屉右上角的文件夹图标管理已导入来源。
3. 点击会话进入阅读。点击头像查看消息和原始节点。点击会话标题查看创建、更新时间和来源版本。
4. 在“会话操作”中切换分支、显示辅助记录、统一展开或折叠、导出完整会话。用户消息的“消息操作”还可以折叠整轮问答。
5. 搜索支持标题和正文。通过筛选按钮选择模型、角色、日期、来源或收藏。正文结果可直接定位到所在分支和消息。日期使用设备本地时区，结束日期包含当天。
6. “阅读设置”支持跟随系统、简体中文、English，点选语言立即生效，字符阈值在保存时生效。可调整超长消息的自动折叠阈值，默认 2,400 个 Unicode 码点。代码块单独折叠。设备重启或应用进程退出后，可继续上次阅读。

7. 在数据来源中点 ZIP 行，查看分卷数、二进制文件数、辅助数据和原始文件。点“浏览全部附件”按文件名或压缩包路径过滤，即使未能归属到消息的资源也可以导出。
8. 消息中的缩略图可点开全屏并双指缩放。点“导出原文件”通过系统文件选择器保存原始字节。引用有明确 URL 才能点开来源详情。只有再次确认才交给外部浏览器。

## 覆盖升级

请保留原应用，直接安装同签名版本。Android 仅允许相同应用 ID 和兼容签名的覆盖安装。更换签名自行构建的 APK 无法覆盖交付版。应用私有副本会在卸载时删除，请始终保留导出原件。数据库从版本 1 迁移到 2，原 JSON 副本、收藏、选定分支、阅读位置和阈值沿用。原本只导入过 JSON 的会话需要再导入对应 ZIP 才有离线媒体。如有同 ID 的多个来源，点击会话标题可切换到 ZIP 版本。

更新记录见 CHANGELOG.md，验收范围见 TEST_REPORT.md，保护上限与未验证项见 LIMITATIONS.md。

## 源码结构

| 路径 | 内容 |
| --- | --- |
| app/src/main/java/dev/cain/archive/JsonFile.kt | UTF-8 字节区间、流式结构扫描、逐块解码和原文读取 |
| PackageReader.kt | SAF 暂存、ZIP 目录校验、流式解压、CRC、SHA-256、文件签名识别 |
| Relations.kt | 辅助文件字段读取、消息附件与引用关系 |
| ComponentText.kt、DisplayPieces.kt | 组件扫描、引用编号、媒体顺序和去重 |
| Media.kt | 缩略图缓存、全屏手势、外部链接确认、资源浏览与导出 |
| Words.kt、res/values、res/values-zh | 语言、字符串、数量格式和地区格式 |
| ArchiveFormat.kt | 导出字段适配、正文提取、父子关系和分支还原 |
| Store.kt | SQLite、FTS4、原子导入、来源管理、检索和三种导出 |
| ArchiveModel.kt | SAF、后台协程、进度、取消、阅读状态、复制 |
| MainActivity.kt、ArchiveFonts.kt | 入口、Material 3 Expressive 主题、自适应导航、字体 |
| Reader.kt、Sheets.kt、RichText.kt | 聊天界面、元数据面板、JSON 树、Markdown、离线数学排版 |
| app/src/main/res | Material Symbols Rounded、应用图标、字体及受限剪贴板文件路径 |
| app/src/test、app/src/androidTest | 生成数据的 JVM 测试与 SQLite 设备端测试 |
| gradle/wrapper、gradlew、gradlew.bat | 完整的 Gradle Wrapper |
| licenses | 第三方组件说明及许可证 |

## 构建

需要 JDK 17、Android SDK Platform 36、Build Tools 35.0.0。最低系统 Android 7.0（API 24），目标 API 35。构建脚本固定 Gradle 8.10.2、Android Gradle Plugin 8.7.3 和 Kotlin 2.1.20。首次同步需要访问 Google Maven、Maven Central 和 Gradle 分发站点。已构建的应用可完全离线运行。

解压后在 Android Studio 中打开包含 settings.gradle 的目录，选择 JDK 17，完成 Gradle Sync。也可以在同一目录执行以下命令。

```bash
./gradlew assembleDebug
./gradlew testDebugUnitTest
./gradlew connectedDebugAndroidTest
./gradlew assembleRelease
```

Windows 将命令里的 ./gradlew 替换为 gradlew.bat。设备测试需要已启动的模拟器或已连接的设备。Debug APK 位于 app/build/outputs/apk/debug/app-debug.apk。Release 构建产出未签名 APK，可以通过 Android Studio 的 Generate Signed App Bundle or APK 选择自己的密钥签名。交付 APK 使用独立签名，签名私钥不包含在工程中。

## 数据与性能

- 导入先按块复制到应用私有目录，再校验 JSON 并建立索引。每个来源独立提交事务。ZIP 的 SAF 输入先落盘，校验中央目录后以生成的私有文件名逐项解包。保留支持的分卷、原始媒体及辅助文件，完成解包即删除临时 ZIP。取消、解析错误或空间不足时回滚当前文件。批量导入中已经完成的来源继续保留。
- 原始文件的 UTF-8 字节副本用于 JSON 查看和导出。正文按块保存到 SQLite，消息目录只读 ID、预览、角色、长度和偏移。导入、检索、元数据读取及 Markdown 解析在后台运行。
- 当前路径从 current_node 沿 parent 回溯到根节点，再反转。节点即使没有 children 数组也能构建分支。可在分支选择器查看其他叶节点。缺失当前节点时使用可到达的叶节点降级，追溯时检测环。
- 同一会话 ID 只占一个会话列表位置。默认选择更新时间较新的来源，相同时选择后导入的版本。点击会话标题可以逐个查看来源版本。全文搜索跨来源、跨分支处理，选择包含匹配内容的版本。相同哈希的 ZIP 会跳过。同一文档 URI 的内容变化时原子替换其副本。更新来源时，路径、分卷哈希、分卷数量和已索引会话数符合复用条件的部分直接迁移索引。其余分卷重新建立索引。
- 中文、英文及标点使用对应的连续子串匹配。三个及以上 UTF-16 单元的关键词先通过 FTS4 三元组候选索引，再核对原文。更短的查询直接扫描。每段保留 256 个单元的前段尾部用于跨段匹配。单个检索词上限 256 个 UTF-16 单元。
- 超过 15,000 字符的单条消息分段阅读，JSON 树每页最多展示 90 行。批量展开仍在当前页内按需渲染。单个 JSON 文件的嵌套深度保护上限为 256 层。
- Markdown/TXT 导出包含所选来源的当前有效路径和其他分支，附节点 ID 与父节点 ID。JSON 导出逐字节复制所选来源中的整个会话对象，保留未知字段和所有分支。

## 显示与隐私

- 消息时刻按设备时区显示。模型、耗时、引用和附件取自导出的实际字段。缺失显示“未记录”。独立导出的推理摘要显示在辅助记录中。
- 支持 CommonMark、GFM 表格与删除线、代码、引用和常用 LaTeX 数学表达式。数学排版在本机运行。未支持的公式显示源文，组件保留可读正文。超长消息跨阅读段切开 Markdown 结构时，局部排版可能不连续，完整内容可复制或导出。
- 附件按来源隔离。程序先找消息中明确记录的 ID、资源指针及导出映射。如果对应文件缺失或多个候选冲突则显示缺失提示。远程图片和链接不会由应用抓取。
- Android 10 及以上使用随包提供的 Roboto 与 Noto Sans SC。Android 7–9 使用系统无衬线及 CJK 回退字体。Android 12 及以上使用系统动态色，较旧系统使用内置浅色、深色方案。
- 私有副本与索引保存在 Android 应用沙盒，关闭系统自动备份。应用清单无需网络或共享存储权限。消息和代码只用于显示。没有聊天正文日志或遥测。
- 小于 128 KiB 的复制内容写入文本剪贴板。更大内容通过只读内容 URI 复制完整 UTF-8 文本，接收应用需支持 URI 粘贴。剪贴板文件位于私有缓存中，下次复制时清理超过一天的旧文件。
