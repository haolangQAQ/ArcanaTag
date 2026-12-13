# PicTag 归档说明（当前唯一有效副本）

生成时间：2026-11-12
归档位置：`D:\PicTagArchive`
规模：**54,287 文件 / 20.986 GB**，已逐组按「文件数 + 总字节数」回读校验，与源完全一致。

## 这是什么

本机 PicTag 软件开发资料的**唯一实体归档**。原先散落在桌面、用户目录、文档、Codex 工作区、微信接收目录的内容，都已集中到这里；C 盘上的原件与副本已收进桌面的待删收集箱，由用户自行删除。

桌面工程入口：`C:\Users\chx27\Desktop\pictag` 是一个**目录联接（junction）**，指向 `D:\PicTagArchive`。桌面上只保留这一个工程入口；另有 `Pigtagapk\` 待删收集箱（见文末），由你自行删除，删掉后桌面就只剩这一个图标。

## 目录结构（主工程平铺在根）

```
D:\PicTagArchive\
├─ PicTagAndroid\           Android 工程（含 JDK / SDK / Gradle / 模型 / 构建缓存）
├─ PicTagDemo\              PC 打标与同步 Demo（含 .venv 虚拟环境）
├─ apk\                     30 个历史 APK（v0.3 ~ v0.31）
├─ design\ gpt-ui\ handoff\ backup\ source\
├─ HANDOFF.md               接手说明
├─ 整理说明.md              上一轮整理说明（文档已过时，见下）
├─ README-整理清单.md       上一轮整理清单（历史记录）
├─ README-归档说明.md       本文件（当前权威说明）
├─ 图库打标 Demo.lnk        PC Demo 快捷方式
├─ PicTag手机标签同步.bat    手机标签同步脚本
├─ _归档_UI空白模板\         UI 空白模板 + 同名 zip
├─ _归档_Codex_UI方案\       Codex UI 美化原始输出（diff / patch / 验证记录）
├─ _归档_微信历史APK\        微信接收分发的 13 个 APK，按 2026-10 / 2026-11 分月
└─ _归档_辅助工程与脚本\     PicTagWrapperTemp、43 个补丁 py、交接 zip
```

`gpt-ui\` 与 `_归档_Codex_UI方案\` 内容相同，前者是上一轮复制进主工程的副本。

## 为什么工程还能编译

`local.properties`、HANDOFF.md、整理说明.md 里的 `JAVA_HOME` / `ANDROID_HOME` / `gradle -p` 命令、`图库打标 Demo.lnk`、`PicTag手机标签同步.bat`、以及补丁脚本里的路径，全部写死为
`C:\Users\chx27\Desktop\pictag\...`。

因为桌面那个名字是**目录联接**而不是普通快捷方式，`C:\Users\chx27\Desktop\pictag\PicTagAndroid` 会透明解析到 `D:\PicTagArchive\PicTagAndroid`，所以这些绝对路径依旧有效，编译与同步不需要改配置。

**换成普通 `.lnk` 快捷方式会立刻让工程编译失败**，请不要替换。

## 需要注意

1. D 盘归档是唯一副本，**不要删除**。若要移动或改名，必须同步修改桌面 junction 的目标，并批量替换上面列出的所有硬编码路径。
2. junction 依赖 D 盘在线。D 盘离线、改盘符或归档被改名，桌面入口会失效，构建与同步随之中断。
3. Gradle 缓存（`.gradle`、`PicTagAndroid\app\build`、`.kotlin`）里含绝对路径，经 junction 一般可解析，但首次构建可能触发缓存重建；`PicTagDemo\.venv` 的部分 Python 工具会规范化真实路径，**虚拟环境存在重建风险**。如启动 Demo 报错，重建 venv 即可，源码未受影响。
4. `HANDOFF.md` / `整理说明.md` 写的最新版是 v0.24，实际 `apk\` 已到 `PicTag-v0.31.apk`；文档还提到桌面根目录有 `PicTag-v0.24.apk`，那份也已不在。原文保持原样未改动，请以上述实际文件为准。
5. 微信聊天里点开历史 APK 附件会提示文件丢失——原件已移入待删收集箱，归档里保留的是副本。
6. `.codex\sessions` 的 PicTag 会话日志、`Documents\deepseek-harness\default-workspace` 的其余约 10.7GB 内容（pnpm 缓存、CherryStudio 归档、模型等）与 PicTag 无关，保留在原位置未动。

## 桌面待删收集箱

`C:\Users\chx27\Desktop\Pigtagapk\` 里存放的全部是**冗余副本与 C 盘原件**，可整个删除：
- 原有的 `01`~`05` 分层副本（20.986 GB，已完整归档到 D 盘）
- `_待删_C盘原件\`：桌面 pictag 原目录、UI 空白模板与 zip、PicTagWrapperTemp、Codex 方案目录、微信 13 个 APK

删除该文件夹前，建议先确认桌面 junction 能正常打开、工程能编译。删除后 C 盘可释放约 40 GB。
