# PicTag 接手说明（v1.0.9）

这份文档是给接手的 AI / 开发者看的。先完整读完，再动代码。

## 1. 项目是什么

一个纯单机、零联网权限的 Android 私人加密图库：

- 导入图片/视频到 App 私有目录
- 媒体 AES-GCM 加密（PTG3 分块 + Keystore 包裹 DEK），数据库 SQLCipher 加密
- 启动 PIN + 可选伪装密码（假密码进入空白伪装图库）+ 默认防截屏与最近任务隐藏（`FLAG_SECURE`）
- 端侧 WD14 ViT v3 + NudeNet 640m 自动打标签（高精度 = 多视野增强 Multi-Crop TTA）、R18 判定
- 领域校准（智能 / 兽人 e621 / 二次元）、严格度（精准 / 均衡 / 高召回）、默认隐藏动漫角色名
- 标签（10,875 条，支持中文 / 英文 / 拼音首字母搜索与自定义阈值，编辑与筛选界面置顶「当前已选」及「★ 喜欢的标签」）、R18、收藏、收藏夹、回收站、批量操作
- 单图标签负反馈：移除后屏蔽自动再标、一键提高/降低该标签阈值、查看器内一键设为喜欢或跳转筛选
- SHA-256 精确去重 + 64 位感知哈希（pHash）视觉相似图清理
- 桌面图标/名称预设 + 自定义桌面快捷方式

所有出现的角色均为成年人。这是私人敏感图库，不能把用户媒体上传到任何服务。

## 2. 当前交付

- 最新 APK：`C:\Users\chx27\Desktop\PicTag-v1.0.9.apk`、`C:\Users\chx27\Desktop\pictag\PicTag-v1.0.9.apk` 与 `C:\Users\chx27\Desktop\pictag\apk\PicTag-v1.0.9.apk`
- `versionName` `1.0.9` / `versionCode` `109`（Room v7 `sourceUri` 原位零复制索引模式、WebP 86% 省空间加密压缩导入、SHA-256 导入自动去重与回收站复原、`PTG3` 随机流式 `MediaDataSource` 视频零等待直播与免解压打标、指纹/面容快捷解锁（保留伪装密码键盘）、网格/瀑布流长按拖选 Drag-to-Select、图库 `🎲 随机漫游` 排序、高分辨率/长条图 4096px 放大解码、系统分享表直入、触控特效设置开关，以及相册页预设按钮排版修复）
- 历史版本 APK：`C:\Users\chx27\Desktop\pictag\PicTag-v1.0.8.apk`（`108`）/ `PicTag-v1.0.7.apk`（`107`）/ `PicTag-v1.0.6.apk`（`106`）/ `PicTag-v1.0.5.apk`（`105`）/ `PicTag-v1.0.4.apk`（`104`）/ `PicTag-v1.0.3.apk`（`103`）/ `PicTag-v1.0.2.apk`（`102`） / `PicTag-v1.0.1.apk`（`101`）
- release 非调试包，`arm64-v8a`，16 KB 对齐，签名使用 `backup/keys/debug.keystore`（与 `~/.android/debug.keystore` 及旧版完全一致，支持直接覆盖安装）
- 本机完整验证：`:app:assembleRelease`（0 警告）与 `:app:testReleaseUnitTest --offline`（45 项全过，0 失败 / 0 跳过），`aapt2`（零联网权限）/ `zipalign -P 16` / `apksigner` 校验全部通过

## 3. 工作目录

- Android 工程：`C:\Users\chx27\Desktop\pictag\PicTagAndroid`
- PC 打标/同步 Demo：`C:\Users\chx27\Desktop\pictag\PicTagDemo`
- 历史与最新 APK：`C:\Users\chx27\Desktop\pictag\apk`
- 签名密钥备份：`C:\Users\chx27\Desktop\pictag\backup\keys`（含 `debug.keystore` 与说明）
- 已移出归档的历史模型：`C:\Users\chx27\Desktop\pictag\backup\unused-models\wd14_eva02\model.onnx`
- v1.0.2 之前的词库备份：`backup/before-v1.0.2/taxonomy.json`
- Room Schema 导出：`PicTagAndroid\app\schemas\com.pictag.app.data.AppDatabase\`（含 `3.json`、`4.json`、`5.json`、`6.json`、`7.json`）

工程里有 JDK 17、Android SDK、Gradle 8.10.2、模型和本地依赖。
`app/src/main/assets/models` 里的 ONNX 权重不要上传到聊天服务，也不要在没有迁移方案时替换。

## 4. 构建与测试

```bat
set JAVA_HOME=C:\Users\chx27\Desktop\pictag\PicTagAndroid\tools\jdk17\jdk-17.0.2
set ANDROID_HOME=C:\Users\chx27\Desktop\pictag\PicTagAndroid\tools\android-sdk
C:\Users\chx27\Desktop\pictag\PicTagAndroid\tools\gradle\gradle-8.10.2\bin\gradle.bat -p C:\Users\chx27\Desktop\pictag\PicTagAndroid :app:testReleaseUnitTest :app:assembleRelease --offline
```

产物：

`PicTagAndroid\app\build\outputs\apk\release\app-release.apk`

校验（应为 `versionCode='108'`、`native-code: 'arm64-v8a'`、零联网权限、对齐 `Verification succesful`）：

```bat
set JAVA_HOME=C:\Users\chx27\Desktop\pictag\PicTagAndroid\tools\jdk17\jdk-17.0.2
set BT=C:\Users\chx27\Desktop\pictag\PicTagAndroid\tools\android-sdk\build-tools\35.0.0
set APK=C:\Users\chx27\Desktop\pictag\PicTagAndroid\app\build\outputs\apk\release\app-release.apk
%BT%\aapt2.exe dump badging %APK%
%BT%\zipalign.exe -c -v -P 16 4 %APK%
%BT%\apksigner.bat verify --verbose --print-certs %APK%
```

安装：

```bat
C:\Users\chx27\Desktop\pictag\PicTagAndroid\tools\android-sdk\platform-tools\adb.exe install -r apk\PicTag-v1.0.8.apk
```

## 5. 关键文件

- `app/src/main/java/com/pictag/app/MainActivity.kt`
  - 设置流、主题、锁屏与伪装密码分发、`FLAG_SECURE`、通知权限、高刷新显示模式；阈值微调回调接到 `SettingsRepository.adjustTagThreshold`
- `GalleryViewModel.kt`
  - 伪装模式隔离、Paging 3 分页筛选流、计数流、`vaultStats`、导入、打标进度、加密迁移、重复/相似扫描
  - `updateTaggingDefaults()`：让「重打标」等不带参数的入口跟随当前设置（领域、严格度、自定义阈值）
- `data/MediaRepository.kt`
  - 导入导出、加密解密、缩略图/大图缓存、pHash 补全、打标批次、回收站、迁移、`media_tag` 同步维护
  - 手动移除标签会写入 `suppressedTagsJson`；`tagPending()` 过滤被该条目屏蔽的标签；手动加回会解除屏蔽
- `data/AppDatabase.kt`、`data/MediaEntity.kt`、`data/MediaDao.kt`、`data/AlbumDao.kt`、`data/MediaQueryBuilder.kt`
  - Room v7（`exportSchema = true`），`MIGRATION_3_4`（`media_tag` 规范化）、`MIGRATION_4_5`（`suppressedTagsJson`）、`MIGRATION_5_6`（`smart_albums`）与 `MIGRATION_6_7`（`media.sourceUri` 可空列，用于原位零复制索引外链本机原文件）、`VaultStats` 统计查询
- `data/CryptoManager.kt`
  - PTG3 分块 AES-GCM、媒体密钥信封、PTG1 兼容
- `data/AutoTagger.kt`
  - WD14 全图 + 多视野局部裁剪融合（Multi-Crop TTA）/ NudeNet 640m 部位定位与 R18 / 级联 / 视频抽帧（居中采样、跳过纯色与近重复帧）
  - `isFullImageOnly()`：构图、人数、分级（`explicit` 除外）、出框/裁切类标签只取全图分数，不从局部裁剪提升
  - `open class` 仅为单元测试替身；启动加载时会清理旧版遗留在私有目录的 EVA02 副本
- `data/TagCatalog.kt`、`data/TaggingOptions.kt`、`data/PinyinSearch.kt` + `assets/taxonomy.json`
  - 10,875 个中文标签、`character` / `furry_domain` 标记、领域校准与严格度阈值偏移、拼音首字母检索
  - `rulesByZh`：同一个中文名可能对应多个词条；`byZh` / `idByZh` / `enByZh` 取词库中靠前的那条
- `data/PerceptualHash.kt`
  - 64 位 DCT 感知哈希与连通聚类
- `data/SettingsRepository.kt`
  - DataStore：主题、布局、栏数、排序、真实 PIN / 伪装 PIN、`FLAG_SECURE`、自定义标签阈值（含原子微调）、打标默认值（模式、领域、严格度、角色名开关）
- `TaggingService.kt`
  - 前台服务通知、进度、ETA、阶段、小米岛 best-effort
- `LauncherIconManager.kt`
  - activity-alias 图标/名称预设、自定义固定快捷方式
- `ui/` 目录：
  - `PicTagApp.kt`、`GalleryScreen.kt`（顶栏支持逐个移除已选筛选标签胶囊）、`CollectionsScreen.kt`、`TrashScreen.kt`、`SettingsScreen.kt`（含「图库概览」）、`ViewerScreen.kt`（`ModalBottomSheet` 宽敞标签编辑抽屉、喜欢标签胶囊置顶高亮、标签菜单支持一键喜欢与跳转筛选）、`VideoPlayer.kt`、`TagComponents.kt`（严格按「当前已选 → ★ 喜欢的标签 → 常用高频 → 分类折叠」排序）、`GallerySheets.kt`、`MediaCards.kt`、`ImportOptionsDialog.kt`、`MechaComponents.kt`（Antigravity 微胶囊粒子场 + 1:1 实时跟手滑动胶囊悬浮底栏，无收藏角标）、`LockScreen.kt`（轨道环徽标与胶囊变形 PIN 点）、`UiUtils.kt`
- `ui/theme/Theme.kt`、`ui/theme/DesignTokens.kt`
  - Google Antigravity 零重力艺术深浅双色系（`#0B0D13` Deep Space / `#FCFDFE` Pure Daylight + `#121317`/`#F2F6FF` 高对比胶囊主按钮 + 光谱粒子色）与弹簧动效规范，搭配 `beyondViewportPageCount = 3` 与 `graphicsLayer` 实时滑动胶囊消除切页卡顿
- `app/src/test/java/com/pictag/app/`（38 项）
  - CryptoManager、Room 3→4→5 与 4→5 迁移及 `5.json` 校验、TagCatalog 领域校准/角色隐藏/严格度/白丝排除/拼音、AutoTagger 融合与抽帧纯逻辑、PerceptualHash、MediaQueryBuilder、PIN/防爆破锁定、打标设置与阈值微调、MediaRepository（含屏蔽后重标不恢复、图库统计）

## 6. 数据与加密

- 媒体文件：`files/media/*.bin`
- 缩略图：`files/thumbs/*.thumb.bin`
- 加密格式：
  - `PTG1`：旧格式，整文件 Keystore 解密，已弃用
  - `PTG3`：4 字节 magic + 4 字节 chunk size + 每 1 MB 一个 12 字节 IV + AES-GCM 密文，AAD 包含 chunk index
- 媒体密钥是随机 32 字节 DEK，由 Android Keystore 主密钥包裹后保存在 SharedPreferences
- 数据库：SQLCipher 加密 `pictag.db`
  - v4：`media_tag` 表以及 `needsReview`、`lowConfidenceTagsJson`、`perceptualHash`、`collectionsUpdatedAt`
  - v5：`media.suppressedTagsJson TEXT NOT NULL DEFAULT '[]'`（该条目上被用户移除、不再自动标回的标签）
- `suppressedTagsJson` 不随「重打标」「重新自动打标全部」清空，也不参与 Wi-Fi 同步
- 不要改格式而不做兼容读取/迁移
- 卸载、清除数据、换机后 Keystore 密钥不可恢复，加密图库无法恢复

## 7. 不能破坏的约束

1. 不增加联网、遥测、广告、第三方 SDK。
2. 不把用户媒体、模型权重、签名文件上传到任何服务。
3. 不改变加密格式、数据库 schema、同步协议而不做兼容和迁移。
4. 不改变 `MediaEntity.tagStatus` 的 pending/done/error 语义。
5. 不删除已有功能；不把业务逻辑搬进 UI 层。
6. 保持 minSdk 29、target/compileSdk 35。
7. 保持 release 非 debuggable、arm64、16 KB 对齐、**零联网权限**。
8. 保持签名和包名 `com.pictag.app`，且 `versionCode` 严格递增（当前 `109`），否则无法覆盖安装。
9. 所有角色均为成年人；不要生成/传播违法内容。

## 8. 实测结论：不要重新启用 `wd14_eva02_q8`

- `assets/models/wd14_eva02/model.onnx` INT8 量化时缺少 `onnx.quant.pre_process`；对纯白/纯灰/纯黑输入都会输出高置信度幻觉标签（`1girl≈0.97`、`solo≈0.8`），而 `wd14_q8` 正常输出 `no_humans`。
- v1.0.1 的 HIGH / CASCADE 把没把握的图交给它，是「高精度反而乱标」的根因。v1.0.2 起高精度与级联都基于同一个 WD14 做 Multi-Crop TTA。
- 想再提升冷门兽人标签上限，走「方案 B」：换入完整量化校准的 e621 原生模型并建立 e621 → 中文映射；不要回头修 EVA02 Q8。

## 9. 已知待办

- `taxonomy.json` 有 226 组中文名重复的词条（如「兽人」= `furry` / `orc`，「脚」= `foot` / `feet`）。代码已按同名分组处理阈值，但建议后续在词库里把译名区分开。
- 3 条规则引用了 WD14 标签表里不存在的名字（`creampie`、`rubber`、`squirting`），永远不会命中。
- 设置里「自定义标签识别阈值」的滑杆范围是 0.15～0.85，查看器微调可到 0.12～0.92，两处范围未统一。
