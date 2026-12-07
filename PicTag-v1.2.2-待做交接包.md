# PicTag v1.2.2 下一轮优化交接包

> 用途：在新对话中快速恢复上下文、零踩坑直接开发并打包验证 **PicTag `v1.2.2`（`versionCode = 122`）**。
> 当前代码基线：已完成 **PicTag `v1.2.1`（`versionCode = 121`）**，所有 **59 项** 本地单元测试通过，APK 已签名对齐并安装在测试机 `T8DQM7TOIRNNW8BU` 上。

---

## 一、工程位置与离线构建环境

- **Android 工程根目录**：`C:\Users\chx27\Desktop\pictag\PicTagAndroid`
- **APK 交付路径（每次发版均需复制两份）**：
  - `C:\Users\chx27\Desktop\PicTag-v1.2.2.apk`
  - `C:\Users\chx27\Desktop\pictag\apk\PicTag-v1.2.2.apk`
- **版本配置文件**：`app/build.gradle.kts`（当前 `versionCode = 121`、`versionName = "1.2.1"`，本轮改完后升至 `122` / `"1.2.2"`）
- **本地离线工具链**：
  - JDK 17：`C:\Users\chx27\Desktop\pictag\PicTagAndroid\tools\jdk17\jdk-17.0.2`
  - Android SDK：`C:\Users\chx27\Desktop\pictag\PicTagAndroid\tools\android-sdk`
  - Gradle 离线命令（PowerShell 5.1 注意用 `;` 而非 `&&`）：
    ```powershell
    Set-Location 'C:\Users\chx27\Desktop\pictag\PicTagAndroid'
    $env:JAVA_HOME='C:\Users\chx27\Desktop\pictag\PicTagAndroid\tools\jdk17\jdk-17.0.2'
    $env:ANDROID_HOME='C:\Users\chx27\Desktop\pictag\PicTagAndroid\tools\android-sdk'
    .\tools\gradle\gradle-8.10.2\bin\gradle.bat :app:testReleaseUnitTest :app:assembleRelease --offline --console=plain
    ```
  - 校验工具：`tools\android-sdk\build-tools\35.0.0\{aapt2.exe, zipalign.exe, apksigner.bat}`
  - 调试手机：`tools\android-sdk\platform-tools\adb.exe`（设备序列号 `T8DQM7TOIRNNW8BU`）

---

## 二、铁律与不可回退的约束

1. **零网络权限**：`aapt2 dump permissions` 严禁出现 `INTERNET`、`ACCESS_NETWORK_STATE`；全流程 `--offline`。
2. **ABI 与对齐**：仅 `arm64-v8a`；发布包必须通过 `zipalign -c -P 16 4` 与 `apksigner verify`。
3. **Room 数据库版本保持 `v9`**：不新增迁移版本号、不破坏已有加密图库数据；`taxonomy.json` 仍保持纯中文无 `[A-Za-z]`。
4. **KSP 注释避坑**：Kotlin KDoc `/** ... */` 内不要写 `[x..y]` 方括号引用，改用反引号。
5. **UI 保留规范**：底部导航「收藏」栏不加角标，不恢复已移除的「待复核」模块。

---

## 三、本轮待做 4 项需求与已定位根因

### 1. 打标时通知栏一跳一跳的（已定位实机录屏与源码根因）
- **用户录屏证据**：`C:\Users\chx27\.gemini\antigravity\brain\0ab4ba90-a07e-415d-aaee-dc9ec6a0321c\.user_uploaded\media_1795881192403_e470ae09.mp4`
- **录屏现象**（23:52 Xiaomi HyperOS 通知中心）：
  - `00:01` 显示 `正在打标 8/11 多视野局部强化识别 1/2...` → **`00:02` 整条通知瞬间消失** → `00:03` 弹回；
  - `00:05` `9/11` → **`00:06` 整条消失** → `00:07` `10/11` 弹回；
  - `00:10` `正在准备打标` → **`00:11` 消失** → `00:12` `正在打标 0/6 JTP-3 兽人细节深度融合...`。
- **源码定位**：
  - `app/src/main/java/com/pictag/app/TaggingService.kt`（全文件 314 行）：
    - `L193-236` 每次 `notify()` 都全新构建 `Notification` 并附带 `miui.focus.param`（`L252-310`，含 `updatable=true`、`filterWhenNoPermission=true`、`param_island`），以及每次传递新引用/重走 `setLargeIcon`、切换 `indeterminate` 状态（`!paused && (preparing || total <= 0)` 在阶段切换时从确定进度变成转圈再变回）。
    - HyperOS 在未获得焦点通知白名单或频繁推送含 `miui.focus.param` 的更新时，会对通知做移除重插动效，造成通知栏条目“掉下去又跳出来”。
  - `app/src/main/java/com/pictag/app/GalleryViewModel.kt`（`L440-555`）：
    - `L500-502`：`phase == "prepare"` 节流只有 `500ms`，主阶段 `1000ms`；阶段 1（`tagPending`）结束后紧接着阶段 2（`runStage2SiglipBatch`）、阶段 3（`runStage3JtpBatch`）分别把 `processed/total` 重置为 `0/N` 并在期间触发 `"prepare"` 状态反复切换进度条形态。
- **改造建议**：
  1. 通知更新期间保持单调/稳定的进度条与静态渠道，**去掉或按开关关闭无权限设备上的 `miui.focus.param` 灵动岛重绘逻辑**（优先确保 HyperOS 普通通知栏零掉线跳动；若保留需先检测小米焦点权限再决定是否附加 extras，无权限时绝对不带 `miui.focus.param`）。
  2. `TaggingService` 固定同一通知 `when` / 不来回切换 `indeterminate`（准备期结束后统一按全流程综合进度 `0..100%` 平滑递增，避免 `8/11 -> 准备 -> 0/6` 重置闪跳），节流拉大到 `>= 1500ms` 且仅当百分比或文案关键状态真的变化时才调用 `notify()`；可复用已创建的 `PendingIntent` 与大图标引用，减少 Binder 开销。
  3. 修改后在 `T8DQM7TOIRNNW8BU` 上实际触发一次多图打标 + 下拉通知栏（或录屏/adb `dumpsys notification`）确认不再闪烁消失。

---

### 2. 导入页面不要做成抽屉式（上滑易误滑回主页导致重选图片）
- **源码定位**：
  - `app/src/main/java/com/pictag/app/ui/ImportOptionsDialog.kt`（591 行，`L107-160`）：当前使用 `ModalBottomSheet(sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), dragHandle = { BottomSheetDefaults.DragHandle() })` 包裹，内部滚动区高度仅 `screenHeightDp * 0.56f`。用户滑动选选项时极易触发 `ModalBottomSheet` 的下拉关闭手势，触发 `onCancel -> viewModel.cancelPendingImport()`，已选图片全部作废。
  - 调用点：`app/src/main/java/com/pictag/app/ui/PicTagApp.kt`（`L1171-1181`）。
- **改造建议**：
  - 将 `ImportOptionsDialog` 从 `ModalBottomSheet` 改为**独立全屏页面式 `Dialog`**（`Dialog(onDismissRequest = ..., properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false))`）或全屏 `AnimatedVisibility` 覆层页：
    - 顶部固定栏：返回/关闭按钮 + 标题「确认导入 N 项」+ 空间预估标签；
    - 中间自然整页 `verticalScroll` 滚动，无底部抽屉拖拽拦截；
    - 底部固定操作条：取消 + 主确认按钮（带 `navigationBarsPadding()`）。
    - 系统返回键若需防误触，可设为点击「取消/左上角返回」才取消，避免滑屏误关。

---

### 3. 设置页面又长又杂乱、字多难抓重点，建议多用抽屉式/折叠收纳
- **源码定位**：
  - `app/src/main/java/com/pictag/app/ui/SettingsScreen.kt`（2,247 行）：
    - 当前主列表依次平铺了：`VaultOverview`（`L286`）、`01 外观与画廊排版`（`L290`）、`02 视频播放策略`（`L382`）、`03 安全与隐私盾`（`L412`）、`04 端侧 AI 自动打标引擎`（`L471`，仅内部有 1 个 `ExpandableSection("更多识别设置")`）、`05 桌面伪装图标与名称`（`L750`）、`06 整库加密迁移与数据维护`（`L806`）、以及 `说明`/`隐私与离线`/`关于`（`L1007-1045`）。
    - `ExpandableSection(title, subtitle, content)` 折叠手风琴组件已在 `L2136-2182` 实现好，可直接复用或扩展带图标/摘要徽标的可折叠卡片！
- **改造建议**：
  - 采用「**主面板只留概览 + 核心高频项，其余各大板块全部做成默认收起的折叠抽屉（手风琴）卡片**」：
    - 每个折叠卡标题旁用 **1 句不超过 12–16 字的短摘要** 说明当前状态（如「AI 自动打标 · 快速模式 · 已启用兽人微调」「桌面伪装 · 当前：默认图标」「存储维护 · 回收站与图库瘦身」「新手教程与离线隐私声明」）。
    - **精简文案与去除多余英文黑话**：让零基础用户一眼看懂每个开关/按钮是干嘛的（避免长段小字解释；高级参数如推理加速/核数/抽帧/单标签阈值放进二级折叠或弹窗里）。
    - 可考虑“默认全部收起”或仅“手风琴互斥展开 1 项”，让设置页首屏干净清爽、一屏见底。

---

### 4. 标签颜色只保留「角色（绿）/ 作品（紫）」
- **源码定位**：
  - `app/src/main/java/com/pictag/app/ui/TagComponents.kt`（`L82-206`）：
    - 当前有 `TagVisualKind { GENERAL, CHARACTER, COPYRIGHT, SPECIES }`；
    - `rememberTagPillPalette`（`L130-187`）和 `viewerTagOverlayColors`（`L189-206`）给 `SPECIES` 配了橙金色，给 `CHARACTER` 配了绿色，给 `COPYRIGHT` 配了紫色。
    - 其调用方在 `TagComponents.kt`（`SelectedTagPill` / `TagChipWithMenu`）、`MediaCards.kt`、`ViewerScreen.kt`、`GalleryScreen.kt`。
- **改造建议**：
  - 保持 `assets/taxonomy.json` 中 `tag_type = "species"` 等分类字段不变（避免影响测试或语义搜索），**仅在 UI 染色映射中把 `SPECIES` 改为返回 `null`（走普通中性标签样式）**，确保整个 App 界面上**只对 `CHARACTER`（绿色）和 `COPYRIGHT`（紫色）做彩色区分**，视觉更克制统一。
  - 同步检查并调整/补充 `TagComponents` 相关单测或 `TagCatalogAndPinyinTest`。

---

## 四、新对话开场提示词（可直接复制发送）

```text
请先阅读 @PicTag-v1.2.2-待做交接包.md，我们在 C:\Users\chx27\Desktop\pictag\PicTagAndroid 继续推进 PicTag v1.2.2（先别急着盲搜整个仓库，按交接包定位的 4 项修改精准推进）：
1. 修复通知栏打标一跳一跳（见交接包录屏路径 media_1795881192403_e470ae09.mp4 与 TaggingService / GalleryViewModel 根因）；
2. ImportOptionsDialog 取消 ModalBottomSheet 抽屉，改成独立全屏页面，防止下滑误退回主页丢选中图片；
3. SettingsScreen 用折叠抽屉收纳各个功能分区，大幅精简长文案和小字，让每项作用一眼看懂；
4. 标签胶囊颜色只保留「角色（绿色）」和「作品（紫色）」，去掉物种的橙色高亮。
改完后升版本号到 v1.2.2（versionCode = 122），在离线环境下跑完单元测试、编译并校验正式包，复制到桌面两个位置并安装到已连接手机验证。
```
