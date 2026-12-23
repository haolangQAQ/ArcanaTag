# 图库整理 Android（PicTag）

当前源码为 `versionName 1.1` / `versionCode 164`（`compileSdk 35` / `minSdk 29` / `targetSdk 35`，仅 `arm64-v8a`，Room **v19**，视觉主干为 `Arcana-Matto-v1-448-Q8.onnx` 或 `Arcana-Matto-Lite-v2.1-384-Q8.onnx`）。

> 源码仓库：https://github.com/haolangQAQ/ArcanaTag
> 签名沿用 debug 证书（可覆盖安装，Room 迁移链与加密图库数据不受影响）。

## v1.1

本版把 `v1.0.0` 之后的 Android 更新统一为正式版本，重点包括：Safety S + DeepGHS 分级复核与待复核状态、帧覆盖与证据轨迹、概念/别名/动作搜索、分层分页与显式排序、主体一致性守卫、可控重打标、套图快照与策略、视频检查点、Media3 播放路径与短视频兼容、Room `15→19` 迁移，以及模型契约和 Release 校验。完整说明见仓库根目录 [`CHANGELOG.md`](../../CHANGELOG.md)。

## hotfix.17

发布工程与模型契约对齐（无运行时行为变化；不更换模型权重；Room 仍为 v19）：

- **`model_io_contract.json` 与实际资产对齐**：按磁盘上的 15 个 ONNX 重新生成（size / sha256 / ir_version / opsets / inputs / outputs / preprocessing / license），补充 WD 词表条目；移除已不存在的 Camie/NudeNet/DINOv2/semantic/student_pro 等 9 个旧条目；把未引用的 `arcana_binary_512_proj.onnx` 标注为未使用资产。
- **契约校验**：新增 `scripts/verify_model_contract.py`（纯标准库，支持目录与 APK）；`scripts/verify_release.ps1` 增加契约覆盖、摘要一致性与“测试素材不得进 release 包”校验。
- **legacy 标注**：`AutoTagger.computeFusedR18`、`TaggingGates.shouldRunNudeNet` 标注为 LEGACY/`@Deprecated`（无生产调用，仅旧测试夹具使用）。
- **测试补齐（androidTest，仅测试构建）**：新增 `RealGifTaggingTest` + `smoke_anim.gif`，在 x86_64 模拟器用真实模型验证 GIF 路径与 `FrameCoverage`。
- **未包含**：阶段 D 离线准确率对比、阶段 E 视频两段式/场景聚合重构、删除 WD/换模型/蒸馏。

## hotfix.16

打标分级确定性修复与低风险提速（不更换模型权重；Room v18→v19）：

- **缺失整图评分不再被弱局部分数补成阴性**：`BinaryRating.withPanels(null, …)` 只有 ≥0.95 的强局部峰值可独立成立，其余保持证据不足并进入待复核。
- **视频/GIF 覆盖统计**：新增 `FrameCoverage`（计划/解码/跳过/评分/缺失/场景覆盖）；任一基础帧或补充帧评分缺失、场景帧未覆盖、正帧未确认都会待复核，不再用“任一帧成功”代表整段有效。
- **旧 R18 黏性修复**：证据不足时保留旧展示值但写入 `ratingReview + ratingStale`（界面显示“待复核 · 上次结果”）；可靠新结论才覆盖。设置页新增“重置自动分级”（保留手动分级、标签、屏蔽词、收藏、相册）。
- **原始证据与派生 explicit 分离**：新增 `RatingEvidence` / `RatingDecision` / `R18TagEvidence` 候选分层；评分轨迹扩展 traceId、帧时间、crop、阈值、策略版本、原始模型输出、标签证据与覆盖。
- **低风险提速**：打标链路跳过未被消费的 PP-OCR rec；暂停无消费者的 Fortuna 侧挂热路径（资产保留）；复用 `VisualExperts` 预处理位图；视频评分专用邻帧/补充帧跳过主模型与向量计算（专项头启用时保留完整路径）。
- **界面文案**：视频抽帧改为 1 fps 固定说明；移除旧的 5–8/12 帧开关；高档位模型名改为 Arcana-Matto + WD。
- **未包含**：M0–M4 离线对比与按域校准器、标签直接翻转规则、视频两段式/场景聚合重构（需要人工标注集与真机数据验证）。

## hotfix.15

排序、重打标、标签类别/物种守卫、视频抽帧与可观测性修复（不更换模型权重）：

- **主页排序（ranked 路径）**：单标签 / 搜索仍保留概念扩展与人工标签加权，但用户显式选择 时间 / 名称 / 最近打标 时，在各相关度层级内按同一筛选的 SQL 排序序列展示；语义分页改为按游标定位，不再假设全局相关度顺序。
- **重新自动打标全部**：默认模式不变（成功后才替换自动标签，保留人工/屏蔽词/手动分级）；新增显式「清空后重打」模式（默认关闭 + 二次强确认），先在同一事务清空自动标签、自动分级、自动 `media_concept` 与稀疏标签头，保留向量与视频检查点；可选同时删除手动标签/屏蔽词/手动分级（默认不勾选）。概览在重打标期间显示「重新打标中 x/N」，并新增独立的「标签关联」总数。
- **老标签一次性对账**：启动时扫描 `tagsJson` 与 `media_tag` 差异，把仅存在于 `tagsJson` 的标签显式落为 `manual`（只执行一次）；此后 `applyAutomaticTags` 以 `media_tag.source` 为唯一人工标签依据，运行时不一致会记录日志并按不丢标签补齐。
- **e621 标签类别 0/3/4/5**：`TagCategory` 运行时派生（general 8677 / copyright 48 / character 2828 / species 1086），101 条复合物种词条（计数/性别/部位/动作）归回通用类；标签芯片配色优先读取数值类别并保留旧后缀回退。
- **主体一致性守卫**：新增 `SubjectResolver`，每个角色最多保留一个具体物种族（同族只留最高分，solo≤1 / duo≤2 / trio≤3 / 未知多人≤2），并修复无人数/性别标签时早退绕过约束的问题。
- **视频 / 动图 1 fps 抽帧**：新增 `VideoSampling`（1 fps，极短保底 3 帧、长视频封顶 240 帧），视频/GIF/诊断预览统一走新采样；长视频场景探针封顶 120；视频检查点 planId 升为 `routed-14`（旧检查点自动失效重算）。
- **可观测与资产**：设置 → 诊断日志新增本机 R18 评分轨迹（结构化 JSONL，可开关/导出/清空，不记录文件名/路径/像素）；模型缺失/降级原因（专家失败、Viddexa→Marqo 降级、专项分类头未提供、OCR 资源缺失）写入诊断；`specialist_v1.json` 明确标注未启用并记日志；补齐打标用 PP-OCRv4 资产（det/rec/keys，SHA-256 与代码常量一致）。

## hotfix.14

打标准确性修复（只改流程与规则，不更换模型权重）：

- **兽人细节增强（e621/JTP 头）默认关闭**：实测该头对纯色/噪声空图也输出 `male`/`female`/`anthro`/`mammal`/`text` 等高分，普通插画库开启会带来大量 `性别不明确`、`e621_*` 误标。设置项改为 opt-in（并换用新偏好键 `enable_furry_jtp_v2`，升级后一律回到关闭），仅兽人图库建议手动开启。
- **JTP 证据门控**：即使手动开启，物种/性别/人数/毛皮等身份类标签必须由 WD/Matto 证据支持或已确认兽人主体；动作/癖好类细节标签保持原行为。
- **兽人确认需解剖证据**：`furry` 分 ≥0.50 且 `snout/pawpads/body_fur/claws` 至少一项 ≥0.35 才算确认兽人；仅 `animal_ears`/`tail`（兽耳娘）不再确认。`jtp anthro+species` 不再能单独确认。
- **人数标签互斥**：同一性别只保留一个人数标签（`2boys` 与 `multiple_boys`/`6+boys` 不再同时出现）；`multiple` 场景下较弱的性别（<0.50 或不足较强侧的 65%）会被丢弃，不再男女同时出现。
- **长条图局部面板不再写回主体证据**：长图 panel 的 WD 原始分不再合并进 `furry`/性别/人数/物种列（原逻辑会把 0.98 的 panel WD 分以 ×0.94 写入全图，造成长图误判兽人）。
- **单 panel 翻盘加严**：`withPanels` 单个局部 ≥0.95（原 0.90）才可改写全图分级，与视频单峰确认口径一致。
- 单元测试 508 例全部通过；用同一目录 200 张图离线复刻复验：`性别不明确` 87.5%→0、`e621_*` 清零、平均标签数 38.5→约 20、人数冲突与男女共存显著下降。

## hotfix.11

正式打标组合 Safety S 与 DeepGHS Anime Rating，沿用手动分级。旧图需重新打标。明确的标签须有对应标签证据，自由描述才会补充向量匹配。套图页统一展示可操作分组，忽略和批量建夹共享结果，独立长图不成组。详见 [安装与验收](../../06-安装包/ArcanaTag-hotfix.11-安装与验收.md)。

## hotfix.10

本版只构建完整离线包。OwenElliott Safety S 负责全年龄和 R18 二分。旧库需重新打标才会更新自动分级，修复搜索索引不改原有分级。搜索合并为一组结果，父词包含已配置的子词。详见 [安装与验收](../../06-安装包/ArcanaTag-hotfix.10-安装与验收.md)。

## v1.0.0 正式版更新重点

- **全新品牌图标**：桌面自适应图标与通知栏纯白镂空小图标同步更新。
- **统一模型命名与设置页优化**：统一 `Arcana-Matto` / `Matto Lite` / `Fortuna` / `Mago` / `Comic Text & Bubble Detector` / `Baberu OCR` / `Qwen3 Manga Translate` 展示口径。

## v1.4.5 更新重点（单图重译、免责声明与安全说明、GitHub Star 入口）

- **单图重新翻译**：大图查看器新增「重新翻译」按钮，清除当前图片翻译缓存并强制重译，不受旧缓存污染。
- **首次启动免责声明**：新增全屏 `FirstLaunchDisclaimerScreen`，用户需向下滑动完整阅读免责声明至底部后才可点击「我同意并进入」；点击「我不同意（退出）」或返回键直接退出应用。
- **安全审查说明与 GitHub 入口**：设置页翻译区与「关于与帮助」补充安全审查、商业 API 账号风控说明与免责声明，并加入个人 GitHub 项目链接（`https://github.com/haolangQAQ/ArcanaTag`）。

## v1.4.4 更新重点（查重防误判与侧边快速滑块）

- **查重误判根治**：过滤全黑/低方差退化感知哈希（`PerceptualHash.isDegenerateHash`），`MediaRepository.scanAllDuplicateGroups` 结合 `blockHash` 与 `dinov2Vec` 严格校验，避免不同图片被误判为重复。
- **全库像素哈希回填与分组拆分**：新增 `backfillAllPixelHashes` 后台回填（排除 `UNSUPPORTED` 状态），并将查重弹窗拆分为「精确重复 / 视觉近似」双标签页，加入 `FastSideScrollbar` 侧边快速滑块。

## v1.4.3 更新重点（DeepSeek / MiniMax 预设、Key 保险箱与余额查询）

- **在线视觉预设扩展**：新增 **DeepSeek（`deepseek-flash`）** 与 **MiniMax（`MiniMax-M3.1-Flash` / `MiniMax-M4`）** 官方预设，支持按厂商独立保存 API Key（切换模型无需重新生成 Key）与余额查询（`queryBalance`）。
- **密集文本与英文翻译增强**：优化小而密集文本的 VLM 与离线 OCR 识别、英文漏翻重试与安全拒答拦截，并在设置页新增「清除翻译缓存」按钮。

## v1.4.2 更新重点（离线翻译修复与在线视觉 API 连通性测试）

- **离线翻译链路修复**：修复 Qwen3 `<think>` 正则误清空译文、长句原样回显日文、OCR 孤立气泡丢字、零填充裁剪与空缓存污染问题；增加 OpenAI 兼容视觉 API 多厂商预设与连通性测试（`testConnection`）。

## v1.4.0–v1.4.1 更新重点（Comic Bubble + Baberu OCR + 内置 Qwen3 GGUF）

- **漫画 OCR 与翻译升级**：引入 **Comic Text & Bubble Detector**（`comic_bubble_det_int8.onnx`）+ **Baberu OCR**（`baberu_ocr/*`），并将 **Qwen3 Manga Translate**（0.6B GGUF）内置打包进 APK。

## v1.3.1 五大问题落地（3D 开关合并、OCR 链路、翻译提示、合规补录）

- **3D「默认全开且关不掉」根治**：陀螺仪视差不再有独立开关，**只看图页顶部「3D 空间」按钮**。未开启时平面图完全不倾斜/不位移（`translationX/Y`、`rotationX/Y` 全为 0），点开启才注册传感器并跑深度推理，再点立即注销；离开看图页清空开关集合并释放全部深度位图。设置页「图片 3D 空间效果」开关与 `onGyro3dEnabledChange` 回调链已删除（`gyro3dEnabled` 字段仅为 DataStore 兼容保留，默认 `false`，不再参与渲染）。
- **翻译 OCR 链路**：① `recognize()` 改为 **JA 优先**，假名占比 ≥ 8% 直接采用（省一半 OCR 时间），占比过低才跑 EN 兜底并按字符数择优；② `mergeBubbles` 改为**两级聚类**（先并查集聚气泡、再按四道闸门聚段落），相邻气泡不再被焊成整栏；③ 竖排判定改为「列宽 < 行高 且 高 > 2.2×宽」，短竖排仅在紧邻同带时按列处理；④ 新增 `MangaOcrNoiseFilter`（删孤立 `g`/`u`/`@`/`%`、压病态重复、丢纯符号行，**只删噪不猜词**）。
- **manga-ocr 外置精修器**：新增 `MangaOcrRefiner`（VisionEncoderDecoder 自回归解码，224×224 + `preprocessor_config.json` 归一化，最多 96 步、每步可取消）。权重**不进 APK**（87 MB + 45 MB），由 `scripts/push_manga_ocr.*` 推送到 `files/models/`；未安装/加载失败/结果不可信一律保留 ML Kit 结果。准入闸门：单行 ≤20 字、≤8 行、总长 ≤96 字。
- **GGUF 未安装提示**：翻译按钮执行前检测外置 GGUF，缺失时用 `TranslationHintPill` 非阻塞提示一次（每张图一次，不弹 Toast、不阻断翻译）。
- **Marian 长句**：`MAX_NEW_TOKENS` 改为 `clamp(字数×2, 96, 320)`，与 GGUF 侧同口径。
- **排序**：`taggedAt DESC, id DESC` 语义不变（0 = 未打标，DESC 天然沉底），补端到端排序测试（部分已打标/严格降序/同时间戳 id 稳定/收藏夹/忽略 sortAsc/清空后沉底）。
- **合规**：`THIRD_PARTY_LICENSES.md` 补 `llama-android`(MIT，内嵌 llama.cpp MIT)、`onnxruntime-android`(MIT)、`sqlcipher-android`(BSD-3-Clause)、Room/Compose(Apache-2.0)，并把 **ML Kit 单列为「专有但可商用」**；新增 `DependencyLicenseWhitelistTest` 覆盖 AAR 与关键依赖。
- **缓存**：翻译缓存 `v4 → v5`（分块与原文都可能变），只清 `cacheDir`，不动数据库。

## v1.3.0 漫画翻译收尾（外置 GGUF 接线、引擎面板、R8 保护）

- **翻译链路**：`ImageTranslator` 日→中改为「**外置 GGUF（Qwen3 0.6b 默认 / 1.7b 可选）优先 → 缺失或推理失败返回 null 时静默回落旧 ONNX Marian**」。
  GGUF 命中时不再跑 ONNX；任一侧抛异常都被吃掉，整图翻译不会因模型问题崩溃。同图内最近 2 条日文原文作为「前文」喂给 GGUF（契约 `takeLast(2)`）。
- **档位解析**：`files/models/` 下按体积校验（0.6b ≥ 100 MB / 1.7b ≥ 300 MB），`adb push` 中断留下的半截文件判为「未安装」而不是硬加载。
- **设置页引擎面板**：`TRANSLATE` 角色不再探 `assets`（GGUF 不进 APK），改探外部目录，可区分「未安装 / 已就绪 / 加载中 / 已加载」并显示真实文件体积；面板每 2 s 重探一次，USB 推完模型无需重启。
- **R8/Release**：新增 `dev.ffmpegkit.llama.**`（JNI 桥接）、契约与模型配置序列化类的 `-keep`，避免 Release 包 `UnsatisfiedLinkError` / 反序列化丢字段（Debug 不复现代码收缩，这类问题只在发版炸）。
- **测试**：新增 `MangaGgufChainTest`（19 例）覆盖档位解析、GGUF→ONNX 回落矩阵、prompt 契约、面板状态与缓存 v2 失效；`testDebugUnitTest` 共 **332 例全绿**，`assembleDebug` / `assembleRelease` 均通过。


## v1.2.9 基线加固（打标会话、查重证据、套图分层、schema v13）

本轮只做缺陷修复与安全止血，不更换模型、词表和向量空间。按终版修复提纲的工作包：

- **WP1 打标会话状态机**：`TaggingSession` + `TaggingSessionController` 单一所有权；阶段 `Idle → Preparing → Running ↔ Paused → Cancelling → Draining → 终态`，原生资源状态独立为 `TaggingWorkerState`（含 `RESOURCE_STUCK`）。取消不再被误记为失败，停止后不再有旧批次续跑。
- **WP1 进度口径**：导入会话「发现阶段」为不确定进度（`fraction = null`），冻结分母后才给确定进度；`fraction = (已完成 + 当前张权重) / 冻结总数`，单调不回退。HUD/通知不再展示单图文件名与单图阶段。
- **WP2 原生资源与位图**：`StudentHeads` 改为单次推理返回值（去掉 3 个 `@Volatile` 共享字段的串图风险）；`inFlightInferenceCount()` 用于资源终态判定；`scaleDown` 非破坏性、`compressThumbWebp` 不再隐式 recycle。
- **WP3 查重证据分离**：`BYTE_IDENTICAL` / `NORMALIZED_PIXEL_IDENTICAL` / `VISUAL_NEAR` 三类证据，**只有前两类可清理**且默认进回收站；近似组只提供预览/对比/建夹。新增全分辨率规范化像素哈希（EXIF 归一、ARGB 行带 SHA-256、算法 ID/版本化、动图/视频标记不支持）。
- **WP4 套图分层**：原始检测缓存（媒体/标签/特征/算法版本）与 UI 投影（相册、忽略、增量）分离；稳定组身份 `stableGroupKey` + `memberSetHash`；取消「超过 60 组静默丢弃」与「覆盖率 ≥80% 跳过」；徽标改为观察持久化计数。
- **WP5 schema v13**：唯一一条 `12 → 13` 迁移（像素哈希六列 + 两个索引、`series_groups` 稳定身份四列、JTP 阶段位修复）。
- **WP6 耐久性与隐私**：导入主文件/缩略图改为 `.part` + `ATOMIC_MOVE` 原子写入，孤儿文件隔离到 `orphan_quarantine/`（不删除）；日志线程安全 + 默认脱敏（文件名/URI/哈希全文），外部镜像默认关闭；标签 SQL 分块（>999 变量保护）；归档密码最少 8 位且界面与后端同一份强度规则。
- **测试**：`app/src/test` 由 33 个测试类扩到 **38 个、284 例全绿**，新增会话状态机、像素哈希、查重证据、`12→13` 迁移、日志隐私五组用例。详见 `docs/测试与环境说明.md`。

## 升级说明（v1.2.9 / Room v13）

- 升级路径：`1 → 2 → … → 12 → 13` 全链路保留，Room 会一次升到当前版本，缺任何一环都会直接失败（迁移测试覆盖 3/4/5/6/7/8/9/10/12 起点）。
- `12 → 13` 只做增量：新增 `media.pixelHash*` 六列（旧行默认「待计算」）与索引、`series_groups` 四个身份列与索引、并只清 `media_ai_features.stageMask` 的 JTP 两位（4 / 16），其他阶段位与业务数据不变。
- 像素哈希需回填：进入「重复与近似整理」可查看回填进度并随时停止；未回填的条目不参与精确像素重复组，也不影响既有标签与相册。
- **降级不可行**：Room v13 数据库不能被旧 APK 直接读取，回退需先导出迁移包再重装。
- 签名与升级演练属发布轮事项，本轮未改动 `signingConfig`。

## v1.0.9 更新重点（大库低剩余空间多维解决方案、零等待流式加密视频、指纹解锁、拖选与排版打磨）

- **解决大库导入存储占用翻倍与手机剩余空间不足问题（五重方案）**：
  1. **原位零复制索引模式（`LINK_EXTERNAL`）**：通过 SAF 持久化权限直接索引手机原文件，仅在加密库保存几 KB 缩略图、SHA-256 与 AI 标签；几十 GB 素材几乎零额外空间占用（删除条目时仅删索引，绝不删除外部原文件）。
  2. **图片高效省空间 WebP 压缩（86% 高画质）**：复制/移动加密入库时可选自动转为高画质 WebP 再 AES-256-GCM 加密，体积减少约 50%～75%；仍基于原图字节计算 SHA-256 去重。
  3. **分批移动加密与一键清回收站**：放宽空间拦截提示，在导入弹窗直接显示回收站可释放体积并提供一键彻底清空。
  4. **导入自动跳过重复项 & 复原回收站**：导入阶段自动比对 SHA-256，跳过重复副本；若存在于回收站则直接恢复而非重新占用加密空间。
  5. **`PTG3` 零等待随机流式加密视频（`MediaDataSource`）**：观看视频与视频抽帧打标直接通过 `RandomAccessFile` 逐块解密（3 块内存 LRU），告别 `cacheDir` 整文件解密缓存占用。
- **体验与交互升级**：
  - 修复相册页「✦ 智能动态合集」右侧模板按钮被长文案挤压成竖条及「视觉查重清理」副标题截断；空态新增一键生成胶囊，弹窗升级为毛玻璃底部抽屉。
  - 新增设置项「触控微胶囊环绕特效」手动开关、本地指纹/面容快捷解锁（`BiometricPrompt`，保留 PIN 键盘以兼容伪装密码）、图库 `🎲 随机漫游` 排序与一键「换一批」、网格/瀑布流长按滑动多选（Drag-to-Select + 边缘自动滚动）、高倍率放大自动切换 `4096px` / 长条漫友好解码、以及系统分享面板直入 PicTag。

## v1.0.8 更新重点（144Hz 全帧率丝滑引擎、触控环绕粒子、流光边框、多字体瀑布流画廊 & 五大功能升级）

- **60Hz～144Hz 自适应丝滑帧引擎 & 动效根治**：
  - 根治滑动时顶部浮点跳变：使用 `NestedScrollConnection` 连续像素积分替代原 `firstVisibleItemIndex * 常数` 跳变公式，并以 `withFrameNanos` 单调时间增量（`dt`）驱动粒子无接缝循环，兼容 60Hz / 90Hz / 120Hz / 144Hz 屏幕。
  - **144Hz 滚动与横滑深度优化**：全模型 `@Immutable`/`@Stable` 跳过无效重组、缩略图第 0 帧同步命中内存 `LruCache`（消除协程闪烁）、后台非当前页自动挂起粒子与流光动画、滚动列表项零硬件阴影开销。
- **全屏点击环绕粒子 + 动态流光环绕边框 + 四声部字体排版 + 瀑布流画廊**：
  - 根视图接入非侵入式 `AntigravityTouchOrbitLayer`（点击/轻划任意位置即激起 14 枚五色微胶囊环绕漩涡，静止态零 CPU/GPU 占用）。
  - 核心操作按钮接入零分配 `SweepGradient` 动态旋转流光边框（`Modifier.orbitingPrismaticBorder`）。
  - 四声部排版体系（几何重黑体 + 光谱渐变字、斜体衬线副标题、等宽带斜杠零技术体 `01 //`、紧凑胶囊体），并新增保留原图画幅比例的**艺术瀑布流（Masonry）**画廊模式。
- **完整实装五大功能改进**：
  1. **布尔组合筛选（`AND / OR / NOT`）**：支持必含 `AND`、任一命中 `OR` 与排除 `NOT` 标签组合。
  2. **智能动态合集（Room v6 `smart_albums`）**：一键将任意筛选规则保存为自动相册，新导入打标作品自动归入。
  3. **无标签 / 少标签快捷补标视图**：图库与筛选抽屉内置一键筛出 `0 个标签` 或 `<2 个标签` 作品。
  4. **移除未加载历史模型减重 ~305 MB**：将 `wd14_eva02/model.onnx` 安全归档至 `backup/unused-models/`，安装包立减 ~305 MB。
  5. **纯离线整库加密迁移包（`.ptvault`）**：基于 `PBKDF2-HMAC-SHA256` + 512 KB 分块 `AES-256-GCM` 流式打包/恢复全部媒体、缩略图、标签、屏蔽记录、收藏夹、智能合集与喜欢标签。

## v1.0.7 更新重点（Google 前端设计艺术 & 交互式反重力 UI 大改版）

- **交互式 3D 反重力粒子星座场 & 光谱极光底座**：
  - 多景深粒子场融合漂浮光谱微胶囊、微轨道圆环、散景光斑与星座连线；锁屏与空状态支持**手指触控物理斥力波涟漪**，各主页顶栏绑定滚动偏移实现**零重组 3D 视差升空**。
  - 深色「深空黑曜 `#06080F`」与浅色「云雾工作台 `#F3F6FC` + 纯白 `#FFFFFF` 悬浮卡」双色系，搭配四色棱镜光谱描边。
- **海报级视差顶栏、Gemini 棱镜命令舱 & 分段滑块筛选器**：
  - 全面告别传统 `TopAppBar` 与琐碎 `FilterChip` 堆砌，升级为带呼吸状态灯的海报级大字标题栏、悬浮毛玻璃操作胶囊、内置 `# 标签库` 分体按钮的棱镜搜索舱，以及弹簧滑块分段轨道与「★ 喜欢标签」一键速筛带。
- **Material 3 Expressive 动态形变与层叠空间**：
  - 底部悬浮玻璃胶囊导航栏加入**水银弹性拉伸形变**（切页途中滑块动态拉伸回弹）与零重力图标悬浮。
  - 网格缩略图按压/多选时触发 **`14dp → 26dp` 超椭圆鹅卵石圆角形变**（静止态零开销，保持 120Hz 满帧）；相册页升级为 **3D 层叠卡组封面**；设置页升级为**加密空间光谱遥测 Bento 仪表盘**；锁屏升级为**三环反向旋转陀螺仪徽标**（每次按键注入动能加速旋转）。

## v1.0.6 更新重点（Google Antigravity 零重力艺术 UI & 标签编辑优先级重构）

- **标签编辑与检索动线升级**：
  - 全屏查看器的编辑标签弹窗升级为宽敞流畅的 `ModalBottomSheet` 抽屉，展示当前已选数量与高对比完成按钮。
  - 单图编辑标签、图库筛选标签、批量增删标签三大面板统一重构顶部优先级：**① 当前已选标签（完整展示不截断，支持一键 `×` 移除及行内一键点亮 `★` 喜欢）→ ② `★` 喜欢的标签（未选排前，一键点选）→ ③ 高频常用标签 → ④ 平滑折叠分类词库**。
  - 全屏查看器底部标签栏将「喜欢的标签」置顶并高亮 `★`；点击标签菜单可直接「设为/取消喜欢该标签」或「在图库中筛选该标签」；图库顶栏已激活筛选胶囊支持逐个点击 `×` 移除。
- **Google Antigravity 零重力艺术视觉与流体弹簧动效**：
  - 全新双主题色板：深色采用 `#0B0D13` 深空黑曜底色搭配离子蓝 `#82B1FF` / 星云紫 `#B9A6FF` / 量子青 `#5CE1E6`；浅色采用 `#FCFDFE` 纯净实验室白底色搭配 `#121317` 曜石黑高对比全圆角胶囊主按钮（Liftoff Pill CTA）。
  - 顶栏、空状态与锁屏融入轻量 `Canvas` 零重力微胶囊光谱粒子场（向上缓慢漂浮，滚动网格零额外开销）。
  - 全新悬浮毛玻璃全圆角胶囊底栏：单一滑动激活胶囊通过 `Modifier.graphicsLayer` 与 `HorizontalPager` 手势进度 1:1 实时物理跟手，切换零重组零卡顿；卡片按压、查看器缩放、分类展开与轨道环锁屏全面接入零重力弹簧动效。

## v1.0.5 更新重点（恢复 Google Photos 风格 UI，保持单机精简与流畅切换）

- **界面回归 Google Photos 风格**：保留 v1.0.3 的经典 Material 3 冰蓝/纯净浅色色系、底部导航栏结构、网格与卡片排版、搜索框、设置分组与像素风 PIN 锁屏。
- **纯单机零联网架构**：完整移除 `SyncServer`、NanoHTTPD 依赖与 `INTERNET` / `ACCESS_NETWORK_STATE` / `ACCESS_WIFI_STATE` 系统权限，所有加密、打标与管理完全在手机本机离线运行。
- **精简界面信息降噪**：移除底部导航栏「收藏」右上角数字角标；全面下线「待复核」筛选按钮、角标提示与查看器复核入口（保留底层 Room v5 表字段以确保旧版无痛覆盖安装）。
- **切页与滑动流畅优化**：保持 `HorizontalPager(beyondViewportPageCount = 3)` 预热四页、跨页跳转 `scrollToPage` + `graphicsLayer` 轻量过渡、底部导航固定测量尺寸（仅 `graphicsLayer` 动画）及缩略图 `asImageBitmap()` 记忆化优化。

## v1.0.2 更新重点（方案 A：兽人 / e621 与小众插画打标精度重构）

- **停用 `wd14_eva02_q8`**：该量化模型对纯色输入也会输出高置信度幻觉标签，是旧版「高精度反而乱标」的根因。高精度与级联改为同一个 WD14 的**多视野增强（Multi-Crop TTA）**：全图 + 1～3 个局部裁剪融合，不加载额外模型；构图、人数、分级、出框类标签只取全图分数。升级后会自动清理私有目录里遗留的 EVA02 副本。
- **领域校准与严格度**：新增「智能 / 兽人 e621 / 二次元」领域校准和「精准 / 均衡 / 高召回」严格度；2,751 个动漫角色名默认不参与自动打标；`白丝` 遇到兽人特征自动排除。设置页与导入弹窗均可调整。
- **单图负反馈**：大图里点标签胶囊可「从此图移除并屏蔽自动再标」「提高 / 降低该标签阈值」。被移除的标签写入 `suppressedTagsJson`（Room v4 → v5 迁移），重打标也不会标回；手动加回即解除屏蔽。
- **NudeNet 部位融合**：复用 NudeNet 640m 的定位结果保守补强 `脚 / 臀 / 腋下 / 腹部 / 露骨内容`。
- **视频抽帧**：改为居中时间点采样，跳过纯色淡入帧与近重复帧；R18 检测按实际分析的帧排程。
- **其他**：设置页新增「图库概览」；批量新建/移除自定义标签、批量标为 R18；修复导入弹窗丢失自定义阈值、「重打标」不跟随当前设置的问题；单元测试扩展到 41 项。

## v1.0.1 更新重点

- **安全与同步修复**：
  - 锁屏 PIN **持久化防暴力冷却**：连续输错 5 次起按 `30s → 120s → 300s` 锁定（强杀重启不绕过），锁屏实时倒计时并禁用按键；真/伪装密码解锁均一致清零计数。
  - 修复 `SyncServer` HTTP/1.1 Keep-Alive `readTextBody` 按 `Content-Length` 精确读取问题；新增路径穿越文件名清洗与 `4 MB` JSON 体积 `413` 保护。
- **查看器与相册体验升级**：
  - 全屏查看器顶栏新增「媒体详情」弹窗（分辨率、体积、MIME、时间戳、SHA-256、pHash、收藏夹归属、R18 开关与复制哈希）；底部标签改为胶囊展示并支持一键切换 R18；底部操作栏新增「删除到回收站」并平滑切换下一项。
  - 收藏夹支持**重命名**、成员 ≥4 项时展示 **2×2 四宫格拼图封面** 与角标数量；回收站新增顶栏一键「清空」。
  - 缩略图加载加入 Shimmer 扫光占位与淡入动画，图库初始分页加载展示骨架屏；全工程 Kotlin 源码 0 编译警告。
- **PC Demo 同步对齐 & 自动化测试扩展**：
  - `PicTagDemo` Web 端新增图片/视频类型、收藏、收藏夹筛选与详情页编辑；新增 6 项 Python 单元测试 + Android 23 项单元测试（含 `SyncServerTest`、`MediaRepositoryTest`、PIN 冷却测试）。

## v1.0.0 更新重点

- **隐私与安全**：
  - 默认开启 `FLAG_SECURE` 防截屏与最近任务预览隐藏（可在设置开关）。
  - 新增**伪装密码（假密码）**：锁屏输入伪装密码进入空白伪装图库，不影响或暴露真实图库。
  - 备份当前实际签名密钥到 `backup/keys/debug.keystore`。
  - Wi-Fi 同步安全加固：每次启动生成一次性随机配对码；取消 URL 参数鉴权，仅接受 `X-PicTag-Token` 请求头并做恒定时间校验；连续 5 次错误锁定 60 秒；15 分钟无操作自动停止。
- **数据库与分页性能**：
  - Room 升级至 v4，开启 `exportSchema = true`（导出 `3.json`、`4.json`）。
  - 新增规范化 `media_tag` 关联表及 `MIGRATION_3_4` 迁移（自动回填已有 `tagsJson`）。
  - 图库/收藏列表全面迁移至 **SQLite 条件查询 + Paging 3 分页**，标签计数、全选、重复查重全部在数据库层完成。
- **打标与模型体验**：
  - 支持 10,875 个标签的**中文 / 英文 / 拼音首字母**检索，常用高频标签置顶，支持单标签识别阈值自定义。
  - 新增边缘低置信度候选项与**待复核**筛选/查看器一键确认。
  - 自动打标内存保护：可用内存紧张时自动释放/串行卸载模型或降级快速模型，批处理结束后自动释放 EVA02 内存。
- **去重与同步**：
  - 新增 **64 位 DCT 感知哈希（pHash）** 视觉相似图识别与库级一键清理（保留清晰/大文件，其余进回收站）。
  - Wi-Fi 同步升级至 **协议 v2**，支持双向同步**收藏**与**收藏夹**，同时向下兼容 v1 客户端；`PicTagDemo/sync_phone.py` 已同步更新。
- **UI 与工程整理**：
  - 拆分原 6860 行 `PicTagApp.kt` 为按页面/组件独立的 13 个 UI 文件。
  - 升级蓝金机甲/钛白冰蓝主题质感：动态极光与精密网格背景、毛玻璃悬浮底栏、弹簧动效与触感反馈锁屏键盘、卡片状态角标。
  - 补全核心单元测试（PTG1/PTG3 加解密、Room 3→4 迁移、标签规则与拼音检索、pHash、SQL 查询构造、PIN/伪装密码）。
  - 清理冗余资源（`taxonomy.json.bak`、废弃 `ic_launcher_v2/v3/v5` 与历史构建日志）。

## 构建与单元测试

> **路径含中文时必须加 `-Pandroid.overridePathCheck=true`**，否则 Gradle 直接拒绝该路径。
> **不要**再用 `-Dorg.gradle.jvmargs="-Dfile.encoding=GBK …"`：GBK 下测试类会批量 `ClassNotFoundException`。
> 现在统一只覆盖堆参数，编码沿用 `gradle.properties` 的 UTF-8。原因与排查过程见 `docs/测试与环境说明.md`。

```bash
export JAVA_HOME="<JDK_17_PATH>"
GRADLE="<GRADLE_8_10_2_PATH>"
JVMARGS="-Xmx6g -XX:MaxMetaspaceSize=1g"

# Kotlin 编译检查
"$GRADLE" compileDebugUnitTestKotlin --no-daemon

# 单元测试
"$GRADLE" testDebugUnitTest \
  -Pandroid.overridePathCheck=true \
  -Dorg.gradle.jvmargs="$JVMARGS"

# 打包（Debug / Release；Release 走 R8，需额外几分钟）
"$GRADLE" assembleDebug assembleRelease \
  -Pandroid.overridePathCheck=true \
  -Dorg.gradle.jvmargs="$JVMARGS"
```

- 产物：`app/build/outputs/apk/debug/app-debug.apk`、`app/build/outputs/apk/release/app-release.apk`（仅 `arm64-v8a`）。
- Release 目前仍用 `signingConfigs.debug` 签名（与历史正式包同一证书，可覆盖安装）；换正式 keystore 属发布轮事项。
- 真机验收见 `docs/真机验收清单.md`；**不要**在没有明确授权时运行 `connectedDebugAndroidTest`（会触碰真机用户数据）。
- 默认全离线运行；仅当用户在设置页主动开启并配置第三方在线视觉 API（如 DeepSeek、MiniMax、阿里云百炼、硅基流动、Gemini、OpenAI 或本地 Ollama / LM Studio）时，才会在看图翻译时向用户指定的接口发起请求。
