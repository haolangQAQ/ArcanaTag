# PicTag Android v1.3.0 修复提纲（只读审查结论 · 未改动任何代码）

> 生成时间：2026-12-12
> 审查基线：`C:\PicTagArchive\03-应用工程\PicTagAndroid`（versionCode 129 / versionName 1.2.9，包名 `com.pictag.app`）
> 技术栈：Kotlin 2.0.21 + Jetpack Compose（BOM 2024.10.01）+ Room 2.6.1 + SQLCipher 4.6.1 + ONNX Runtime 1.23.2；minSdk 29 / targetSdk 35 / compileSdk 35；ABI 仅 `arm64-v8a`
> **本轮会话未修改、未新建、未删除任何工程文件**，仅读取源码与文档；本文件为唯一产出。

---

## 0. 阅读说明

| 章节 | 内容 |
|---|---|
| 第 1 章 | 用户反馈的 10 个问题，逐条给「现象 → 根因链 → 证据（文件:行号 + 代码原文）→ 修复方向 → 验收标准」 |
| 第 2 章 | 全量源码排查（打标/查重/套图之外的其余部分），P0/P1/P2 分级 |
| 第 3 章 | 《Pictag Android V2 Upgrade Plan (2).md》与当前工程现状的差距对照 |
| 第 4 章 | 建议实施顺序（分批、可独立验收） |
| 第 5 章 | 测试缺口清单 |
| 附录 A | 本轮审查覆盖的文件清单 |
| 附录 B | 术语与关键常量速查 |

**证据约定**：所有断言均标注 `文件:行号`。凡我未能验证的怀疑，统一写在对应条目的「不确定」小节，不混进结论。

---

## 1. 用户反馈的 10 个问题

### 问题 1｜打标进度条显示的不是整个流程，而是「一张图片的 8 个流程」

#### 现象
进度条走完一轮 8 个台阶就归零重走；`processed/total` 永远是 `x / 8`；界面上还能看到「正在解密…」「正在多视野增强…」「正在融合…」这类**单张图片内部阶段名**来回跳。

#### 根因链（三层叠加）

**第一层：进度分母被切成 8 张一批。**
`app/src/main/java/com/pictag/app/data/ImportCoordinator.kt:29`
```kotlin
const val TAGGING_BATCH_SIZE = 8
```
`app/src/main/java/com/pictag/app/data/MediaRepository.kt:394`（注释即写明「每落库 TAGGING_BATCH_SIZE 张就把 mediaId 推给打标队列」）、`:472` 与 `:481`
```kotlin
if (pendingTagBatch.size >= ImportCoordinator.TAGGING_BATCH_SIZE) drainBatch()
```
`app/src/main/java/com/pictag/app/GalleryViewModel.kt:597-607` 消费者每收到 8 张就调一次 `tagPending(..., targetIds = batch.toSet(), fromImport = true)`：
```kotlin
importTagConsumer = viewModelScope.launch(Dispatchers.IO) {
    for (batch in batches) {
        if (batch.isEmpty()) continue
        tagPending(options = options, targetIds = batch.toSet(),
                   includeBackfill = false, fromImport = true)?.join()
    }
}
```
`MediaRepository.kt:2930-2939` 里 `tagPendingInternal` 的 `pending` 长度就是这 8 张，`:3001-3003`
```kotlin
val totalItems = pending.size
val tracker = TaggingProgressTracker(totalItems)
```
`app/src/main/java/com/pictag/app/data/TaggingProgress.kt:96-101` 的口径
```kotlin
val fraction: Float
    get() = if (total <= 0) 0f
            else ((completed + currentItemFraction) / total).coerceIn(0f, 1f)
```
⇒ **分母是 8，不是整批**。每批结束后 `GalleryViewModel.kt:1034` 的 `finally { runCatching { TaggingService.stop(getApplication()) } }` 停掉前台服务，`GalleryViewModel.kt:818` 下一批又 `TaggingService.start(getApplication())`，而 `TaggingService.kt:207-216` 的 `start()` 会 `resetSessionState()`：
```kotlin
fun start(context: Context) {
    runCatching {
        ensureChannel(context)
        resetSessionState()
        ContextCompat.startForegroundService(context, Intent(context, TaggingService::class.java))
    }
}
```
`TaggingService.kt:189-196` 的 `resetSessionState` 把 `highWaterPercent = 0`、`hasEnteredDeterminate = false`、`lastSnapshot = null` 全部清零 ⇒ 通知栏进度也每 8 张回零。

**第二层：单张内部 8 个台阶被逐字推到 UI。**
`app/src/main/java/com/pictag/app/data/TaggingProgress.kt:11-50` 的 `TaggingStageWeights` 定义了 8 个可见台阶：
```kotlin
const val DECODE = 0.02f
const val MAIN_MODEL = 0.22f
const val DETAIL_CROPS_START = 0.35f
const val DETAIL_CROPS_END = 0.63f
const val CAMIE_FUSION = 0.66f
const val NUDE_DETECT = 0.74f
const val SIDE_MODELS = 0.88f
const val FINALIZE = 0.96f
const val ITEM_DONE = 1.00f
```
`MediaRepository.kt:3036-3048` 的局部 `report()` 把这些阶段名原样作为 `stage` 推给 UI：
```kotlin
fun report(stage: String, itemFraction: Float) {
    onProgress(TaggingProgress(
        processed = tracker.completed, total = totalItems,
        fileName = entity.displayName,
        fraction = tracker.onItemProgress(itemFraction),
        etaMs = lastEtaMs, stage = stage, failedCount = failed,
    ))
}
```
`app/src/main/java/com/pictag/app/ui/MechaComponents.kt:1640-1650` 把 `state.stage` + `state.currentFileName` 逐字显示：
```kotlin
val detailText = buildString {
    val stageStr = state.stage.ifBlank { state.label }
    if (stageStr.isNotBlank()) append(stageStr)
    if (state.currentFileName.isNotBlank() && state.currentFileName != stageStr &&
        state.phase != "prepare") {
        if (isNotEmpty()) append(" · ")
        append(state.currentFileName)
    }
}.ifBlank { "正在离线识别标签…" }
```
`app/src/main/java/com/pictag/app/TaggingService.kt:346-355` 通知栏同样把 `stage` 当正文。

**第三层：每张结束额外再推一条「已完成第一阶段识别」。**
`MediaRepository.kt:3227-3242`
```kotlin
val progressStage = if (itemOutcome == TaggingItemOutcome.FAILED) {
    "已跳过失败项（累计失败 $failed 项），继续下一项…"
} else {
    "已完成第一阶段识别"
}
onProgress(TaggingProgress(..., stage = progressStage, ...))
```
这条在 `GalleryViewModel.kt:886` 的节流里因为 `isFinal`/`failedChanged` 而被放行，直接造成可见的阶段文字跳动。

#### 修复方向
1. **进度提到会话级**。在 `app/src/main/java/com/pictag/app/data/TaggingRuntime.kt` 增加会话累加器（`sessionProcessed` / `sessionTotal` / `sessionFraction`），`TaggingProgressTracker` 增加 `baseCompleted` 与 `baseTotal` 构造参数：
   ```kotlin
   class TaggingProgressTracker(
       private val baseCompleted: Int,
       private val total: Int,
   )
   fun fraction() = ((baseCompleted + completed + currentItemFraction) / total)
   ```
   `tagPending` 启动时从 `TaggingRuntime.sessionSnapshot()` 带入上一批已完成数；仅当队列真正空了才清零。
2. **导入链路不要每 8 张起一次 `tagPending`**。`ImportCoordinator.TAGGING_BATCH_SIZE` 只用于「落库节流 / 推 id」，改为单一 session 持有全量 id 列表，`tagImported` 内部按 8 张落库、进度按全量算。
3. **UI 只保留整批口径**。`MechaComponents.kt:1640-1650` 与 `TaggingService.kt:346-355` 的 `stage` / `currentFileName` 改为「正在处理第 N 张 / 共 M 张」；删除 `MediaRepository.kt:3227-3242` 这条「已完成第一阶段识别」的播报（或标记 `silent = true` 不触发 notify）。
4. **`TaggingService.start()` 改幂等**：`if (activeInstance != null) return`，且会话状态（`sessionWhenMs` / `hasEnteredDeterminate` / `highWaterPercent` / `lastSnapshot`）迁到 `TaggingRuntime`，避免跨批重置。

#### 验收标准
- 导入 100 张图：进度条从 0% 单调走到 100%，中间不回零、不回退。
- HUD 与通知栏只显示「已处理 N / M」+ 百分比 + 整批剩余时间，**不出现任何单张阶段名或文件名**。

---

### 问题 2｜取消任务后进度条还会莫名继续打标

#### 现象
点「结束」后进度条仍在走、通知栏仍在刷新，甚至取消后又自动开始新一批。

#### 根因链（四处断点）

**断点 A（最致命）：取消信号被当成普通失败吞掉。**
`app/src/main/java/com/pictag/app/data/TaggingWatchdogClock.kt:202-206`
```kotlin
if (isCancelled()) {
    onAbandon()
    runCatching { future.cancel(true) }
    throw InterruptedException("用户已停止打标")
}
```
抛的是 `InterruptedException`，但 `app/src/main/java/com/pictag/app/data/TaggingGates.kt:62-63` 只放行 `CancellationException`：
```kotlin
fun shouldIsolateFailure(error: Throwable): Boolean =
    error !is java.util.concurrent.CancellationException
```
`MediaRepository.kt:3161-3170` 的 `catch (e: Throwable)` 于是把 `InterruptedException` **隔离成一条普通失败**，只在标志位仍为 true 时才停：
```kotlin
} catch (e: Throwable) {
    if (!TaggingGates.shouldIsolateFailure(e)) throw e
    if (taggingCancelled) { stoppedByUser = true; break }
```
`MediaRepository.kt:3192` 还会 `runCatching { mediaDao.markTaggingFailed(entity.id) }` —— **取消被记成一次打标失败**。

**断点 B：标志位被复位。**
`GalleryViewModel.kt:809`（每批开头）
```kotlin
repository.taggingPaused = false
repository.taggingCancelled = false
```
`GalleryViewModel.kt:1024-1026`（每批结尾）
```kotlin
} finally {
    repository.taggingPaused = false
    repository.taggingCancelled = false
```
取消后若下一批启动，旧取消信号被抹掉。

**断点 C：导入消费者会重新拉起任务。**
`GalleryViewModel.kt:597-607` 的 `importTagConsumer` 循环**不被 `TaggingRuntime.stopNow()` 触碰**。`tagPending` 的代际检查（`GalleryViewModel.kt:762-766`）
```kotlin
val generation = TaggingRuntime.queueGeneration()
...
if (_decoyMode.value || generation != TaggingRuntime.queueGeneration()) return@withLock
```
只拦「已排队但尚未启动」的那一批；**取消之后新发起的批次拿到的是新代际，直接放行**。

**断点 D：协程取消不打断阻塞调用。**
`MediaRepository.kt:3915-4033` 的 `tagEntityWithWatchdog` 把工作丢进 `taggingWorkerExecutor` 单线程（`:3876-3884`），主协程阻塞在 `TaggingWatchdogClock.kt:199` 的
```kotlin
return future.get(clock.pollIntervalMs, TimeUnit.MILLISECONDS)
```
`Job.cancel()` **不会**打断这个阻塞调用，只有 400ms 轮询里的 `isCancelled()` 才生效；而 `MediaRepository.kt:290-295` 的 `awaitTaggingUnpaused()` 在不暂停时**不挂起、也没有 `ensureActive()`**：
```kotlin
private suspend fun awaitTaggingUnpaused(): Boolean {
    while (taggingPaused && !taggingCancelled) { delay(150) }
    return !taggingCancelled
}
```
⇒ 协程被取消后循环不会退出。

#### 修复方向
1. `TaggingGates.kt:62-63` 改为同时放行 `InterruptedException`：
   ```kotlin
   fun shouldIsolateFailure(error: Throwable): Boolean =
       error !is java.util.concurrent.CancellationException &&
       error !is InterruptedException
   ```
2. `MediaRepository.kt:3030`（for 循环体开头）与 `:3058`（单张完成后）加 `currentCoroutineContext().ensureActive()`；`awaitTaggingUnpaused()` 内也加。
3. 取消标志改为**会话对象**：`class TaggingSession { val cancelled = AtomicBoolean(false); val paused = AtomicBoolean(false) }`，`MediaRepository` 接收 session 参数而不是读写单例上的 `@Volatile var`（`MediaRepository.kt:284-288`）。`runTagging` 的 `finally` 只清自己那一代的标志。
4. `TaggingRuntime.stopNow()`（`TaggingRuntime.kt:180-195`）同时取消导入消费者：
   ```kotlin
   importTagConsumer?.cancel()
   importTagBatches.cancel()
   ```
   并去掉 `if (!current.running) return` 的早退（改为按 session 判断），否则状态已置 false 时取消静默失效。
5. `TaggingWatchdogClock.kt:202` 的取消分支补 `future.isDone` 竞态兜底（现在只有 `shouldTimeout` 分支有，`:216-224`），避免把刚完成的结果当取消丢弃。

#### 验收标准
- 打标途中点「结束」：500ms 内进度条停止、通知栏消失、不再产生任何 `mediaDao` 写操作。
- 取消后 10 秒内不产生新的 `TaggingJob`，诊断日志无 `tag_failed` 条目。
- 单测：`TaggingGates.shouldIsolateFailure(InterruptedException()) == false`。

---

### 问题 3｜进度条点击「结束」后立刻退出 App

#### 现象
点「结束」的瞬间进程消失（无崩溃弹窗、无 ANR）。

#### 根因链
全工程 `grep` 确认**没有任何主动退出代码**（无 `finish()` / `exitProcess` / `System.exit` / `killProcess` / `finishAffinity` / `moveTaskToBack`；只有 `TaggingService.kt:77` 与 `:102` 的 `stopSelf()`）。⇒ 这是**原生崩溃或系统级异常**，两条最可能的路径：

**路径 A：OrtSession 在工作线程仍在推理时被 close（SIGSEGV）。**
`MediaRepository.kt:3377-3385`
```kotlin
} finally {
    runCatching { pendingVideoReps.clear() }
    runCatching { retireTaggingWorkerExecutor() }
        .onFailure { AppLogger.w("Tagging", "retireTaggingWorkerExecutor failed: ${it.message}") }
    runCatching { autoTagger.releaseHighSession() }
    runCatching { autoTagger.releaseAllSessions() }
}
```
`MediaRepository.kt:3886-3908` 的 `retireTaggingWorkerExecutor` 在 `shutdownNow()` 后只 `awaitTermination(500L)`，**超时照样往下走**：
```kotlin
toShutdown.shutdownNow()
val wasInterrupted = Thread.interrupted()
runCatching { toShutdown.awaitTermination(awaitMs, TimeUnit.MILLISECONDS) }
```
被 `future.cancel(true)` 打断的线程在 ONNX 原生推理里**不会立刻返回**（`AutoTagger.kt:833`/`:1287` 的 `Thread.currentThread().isInterrupted` 只在 GIF/视频关键帧循环里检查）。随后 `AutoTagger.kt:491-498`
```kotlin
@Synchronized
fun releaseAllSessions() {
    releaseStage1Sessions()
    releaseSiglipVisionSession()
    releaseDinoSession()
    releaseCamieSession()
    releaseJtp3Session()
    releaseSiglipTextSession()
}
```
→ `AutoTagger.kt:233` `ManagedCloseable { session.close() }` 关闭正在使用的 session ⇒ use-after-close ⇒ **进程瞬间消失**。

**路径 B：通知栏「结束」走的是不 `startForeground` 的服务分支。**
`TaggingService.kt:34-39`
```kotlin
override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    val action = intent?.action
    if (action == ACTION_TOGGLE_PAUSE || action == ACTION_STOP_TAGGING) {
        runCatching { TaggingRuntime.handleServiceAction(action) }
        return START_NOT_STICKY
    }
```
若此刻服务已被 `TaggingService.stop()`（`GalleryViewModel.kt:1034`，每批 finally 都调）销毁，`TaggingService.kt:409-414` 的 `PendingIntent.getService` 会在后台重新拉起服务 ⇒ Android 12+ `BackgroundServiceStartNotAllowedException` / FGS 未在 5s 内 `startForeground` ⇒ `ForegroundServiceDidNotStartInTimeException`，主线程抛出即崩。

**路径 C（放大因素）：`onTrimMemory` 二次关闭在用 session。**
`app/src/main/java/com/pictag/app/PicTagApplication.kt:28-40`
```kotlin
val taggingActive = com.pictag.app.data.TaggingRuntime.isRunning()
if (taggingActive) {
    if (level >= TRIM_MEMORY_RUNNING_LOW) container.releaseAuxTaggingMemory()
} else {
    if (level >= TRIM_MEMORY_BACKGROUND) container.releaseTaggingMemory(all = true)
    else if (level >= TRIM_MEMORY_RUNNING_LOW) container.releaseTaggingMemory(all = false)
}
```
`runTagging` 的 `finally`（`GalleryViewModel.kt:1025-1026`）已把 `taggingCancelled` 复位、`TaggingRuntime.publish` 把 `running` 置 false，但被放弃的 worker 线程**仍在跑**；此时系统若发 `onTrimMemory`，就会走 `releaseTaggingMemory(all = true)` → 再次对在用 session 调 close。

#### 修复方向
1. `MediaRepository.kt:3379` 改为 `retireTaggingWorkerExecutor(awaitMs = 30_000L)`，并且**未终止时跳过** `releaseHighSession()` / `releaseAllSessions()`：
   ```kotlin
   val workerStopped = retireTaggingWorkerExecutor(awaitMs = 30_000L)
   if (workerStopped) { autoTagger.releaseHighSession(); autoTagger.releaseAllSessions() }
   ```
   更稳的方案：给 `AutoTagger` 增加 in-flight 计数，`releaseAllSessions()` 在计数 > 0 时只 `requestClose()`（`ManagedCloseable` 已有引用计数，`:164-226`），由最后一个 `releaseUse()` 真正 close。
2. 通知动作改用 `PendingIntent.getForegroundService`（`TaggingService.kt:403-414`），且 `onStartCommand` 的 action 分支在 `activeInstance == null` / 未处于前台时立刻 `stopSelf()` 并 `return`，不静默返回。
3. `PicTagApplication.kt:28` 的判断改为 `TaggingRuntime.isRunning() || TaggingRuntime.hasInFlightWorker()`。
4. `GalleryViewModel.kt:993-1002` 的 `catch (CancellationException)` 里 `publishTaggingState` 后 `throw e` 是对的（必须重抛取消），但 `finally`（`:1024-1035`）与通知动作线程存在并发竞争 —— `TaggingService.kt:45` 用 `synchronized(Companion)`、`:239` 用 `synchronized(this)`，**不是同一把锁**。会话状态需统一到一把锁，或整体迁到 `TaggingRuntime`。

#### 验收标准
- 打标途中点「结束」：App 不退出，进度卡片消失，诊断日志有「用户请求停止」条目且无 native crash 栈。
- 连续点 10 次「结束」不出问题。

---

### 问题 4｜停止打标后莫名其妙把整个软件退了

与问题 3 同源（都是「结束后进程消失」），但触发点在**停止流程的收尾阶段**，另有两条独立放大因素：

1. **锁混用**：`TaggingService.kt:45` 的 `synchronized(Companion)` 与 `:239` 的 `synchronized(this)` 并发读写同一组会话状态（`sessionWhenMs` / `hasEnteredDeterminate` / `highWaterPercent` / `lastSnapshot`），`GalleryViewModel.kt:1034` 的 `TaggingService.stop()` → `onDestroy`（`TaggingService.kt:83-93`）会 `clearSessionState()`，而通知动作的 `onStartCommand` 可能正在并发重建通知。
2. **in-flight worker 未停就复位标志**：`GalleryViewModel.kt:1025-1026` 立刻把 `taggingCancelled` / `taggingPaused` 置 false，被放弃的 worker 线程继续跑，随后 `PicTagApplication.kt:35-38` 的 `onTrimMemory` 判定 `isRunning() == false` → `releaseTaggingMemory(all = true)` → close 在用 session。

#### 修复方向
除问题 3 的全部修复外，追加：
1. `TaggingService` 的会话状态统一到一把锁（或全迁到 `TaggingRuntime`）。
2. `finally` 里在 worker 真正终止前**不要**复位 `taggingCancelled`（改为 session 对象随 job 一起丢弃）。
3. `PicTagApplication.kt:28` 用 in-flight 计数判断（见问题 3-③）。

#### 验收标准
- 停止打标后 App 保持前台，10 秒内无崩溃；`adb logcat` 无 `Fatal signal 11` / `SIGSEGV`。

---

### 问题 5｜「发现相似画面」除了「保留某一张」，应增加「统一建文件夹」选项

#### 现状盘点
`app/src/main/java/com/pictag/app/ui/SimilarMediaSheet.kt` **已有建夹能力，但藏在多选模式之后**：顶栏 `:156`「多选入册」，多选态 `:370` 全选 / `:379` 反选 / `:388`「合入收藏夹 (+N)」→ `:338` 输入框 → `:351`「创建并加入」，`:397-406` 已有夹快捷按钮。`showCreateAlbumInput` / `multiSelectMode` 默认 false（`:96`、`:98`）。

**真正的缺口在另外两个入口**：
- `app/src/main/java/com/pictag/app/ui/ViewerScreen.kt:1669-1768`「内容完全相同」对话框、`:1771-1872`「相似画面比对」对话框 —— **只有「保留选中项」+「取消」**（`:1783` 文案「保留清晰度更高的一份，其余移入回收站。」，confirmButton `:1855-1861` 调 `viewModel.moveToTrash(removeIds)`）。
- `app/src/main/java/com/pictag/app/ui/GallerySheets.kt:615-981` 的 `DuplicateCleanupDialog` —— 每组只有「清理本组」（`:814`）、底部「一键清理 (N 项进回收站)」（`:955`），**无任何归档入口**。

#### 可直接复用的能力
| 能力 | 位置 |
|---|---|
| 单组建夹 | `GalleryViewModel.kt:1537-1560` `fun createAlbumWithItems(name, orderedIds, coverMediaId, readMode, clusterKind, collapseInGallery, onCreated: (Long?) -> Unit)` |
| 批量建夹 | `GalleryViewModel.kt:1562-1569` `suspend fun createAlbumsBatch(requests: List<BatchAlbumCreateRequest>): BatchAlbumCreateResult`（`MediaRepository.kt:1938-...`） |
| 并入已有夹 | `GalleryViewModel.kt:1352-1355` `fun addToAlbum(albumId: Long, ids: List<Long>)` |
| 仓库层（含重名复用） | `MediaRepository.kt:1880-1932` `suspend fun createAlbumWithItems(...)`，`:1893-1904` 重名自动复用旧夹 |
| 参考实现 | `ui/SeriesOrganizerSheet.kt:496-548` |

#### 修复方向（具体接入点）
1. **`ViewerScreen.kt:1771-1872`（相似画面比对）加第三个按钮「统一建文件夹收纳」**：
   ```kotlin
   TextButton(onClick = {
       val ids = candidates.map { it.first.id }.sortedBy { /* takenAt */ }
       viewModel.createAlbumWithItems(
           name = "${current.name.substringBeforeLast('.')} 等相似组",
           orderedIds = ids,
           clusterKind = "visual_alt",
           collapseInGallery = true,
       ) { id -> if (id != null) viewModel.refineAlbumClusterTags(id) }
   }) { Text("统一建文件夹收纳") }
   ```
   同屏再加「并入已有收藏夹」下拉（复用 `viewModel.addToAlbum`）。
2. **`ViewerScreen.kt:1669-1768`（内容完全相同）同样加**，组内先按 `takenAt` 排序，保证建夹后阅读顺序正确。
3. **`GallerySheets.kt:806-815` 每组加「整组建文件夹」** + 底部加「一键全部建夹」，成功后 `refreshTick++`。
4. **`SimilarMediaSheet.kt:326` 结果非空时默认给「一键整组建夹」**，不必先进入多选模式（把 `multiSelectMode` 的入口从「多选入册」提升为结果区的主按钮）。

#### 顺带发现的相关缺陷
- `SimilarMediaSheet.kt:130-132` 的 `activeSelectedIds` 按当前 tab 过滤，而 `checkedIds` 跨 tab 共享 ⇒ **切换 tab 后已选项被静默丢弃**。
- `ViewerScreen.kt:2000-2003` 建夹成功后直接关闭弹层，**不刷新结果列表**（用户以为没生效）。

#### 验收标准
- 三个入口（查看器「内容完全相同」、查看器「相似画面比对」、全库「重复与相似图清理」）都能一键整组建夹。
- 建夹后结果列表立即移除该组，并有 Toast 提示夹名。

---

### 问题 6｜视觉查重仍会把差分/套图识别成「需要清理的重复」

#### 核心原则（用户要求）
> **只有内容完全一样的两张图片，才应该被识别成「查重」；差分/套图一律不得出现在可删除列表里。**

#### 根因链：四套判定并存，最宽的一套直接连删除

| # | 入口 | 判定 | 位置 |
|---|---|---|---|
| 1 | 查看器「发现 N 个相似画面」→「保留一张其余进回收站」 | **纯 pHash 汉明距离 ≤ 8** | `ViewerScreen.kt:428` → `MediaRepository.kt:4335-4360`；阈值 `PerceptualHash.kt:18` `DEFAULT_SIMILAR_MAX_DISTANCE = 8` |
| 2 | 查看器「内容完全相同」 | 字节 SHA-256 `contentHash` 相等 | `ViewerScreen.kt:414` → `MediaRepository.kt:4331-4333`（`mediaDao.findAllByHash`） |
| 3 | 全库「重复与相似图清理」 | `strictMaxPHash = minOf(maxDistance, 1)` + 画幅对数差 > 0.015 跳过 + `strictBlockExactMatch` | `GallerySheets.kt:626` → `MediaRepository.kt:4362-4467`（`:4406`、`:4421`、`:4428-4432`） |
| 4 | 找相似弹层 Tab2「视觉查重·完全重复」 | 画幅差 ≤ 2% + pHash ≤ 2 | `SimilarMediaSheet.kt:106-113` → `SeriesClusterDetector.kt:49-59` |

**问题 A：「相似」直接当「重复」执行删除。**
`ViewerScreen.kt:1783` 文案「保留清晰度更高的一份，其余移入回收站。」，`:1855-1861` 的 confirmButton 调 `viewModel.moveToTrash(removeIds)`。而 `MediaRepository.kt:4342-4345` 里 `findSimilarMedia` 明确**排除了字节相同的图**：
```kotlin
.filter { other.id != entity.id &&
    (entity.contentHash.isNullOrBlank() || other.contentHash != entity.contentHash) }
```
⇒ **出现在「相似画面比对」里的图必然不是字节相同的图，却仍被提供删除**。这是逻辑自相矛盾。

**问题 B：pHash 结构性不敏感。**
`app/src/main/java/com/pictag/app/data/PerceptualHash.kt:16-17`
```kotlin
const val SIZE = 32
const val LOW_FREQ = 8
```
`:62-105` 的 `computeDctHash` 排除 DC 后与中位数比较 63 个 AC 系数 ⇒ 换表情、加字、裁边等 < 10% 的改动通常只翻转 ≤ 2 位。套图差分的汉明距离落在 0–8 是常态。工程自带的单测也承认这点：`app/src/test/java/com/pictag/app/PerceptualHashTest.kt:31-38` 断言亮度平移 22 灰阶仍 `dist <= 6`。

**问题 C：pHash 实现缺陷（bit 63 恒为 0）。**
`PerceptualHash.kt:99-102`
```kotlin
for (i in 1 until coeffs.size) {
    if (coeffs[i] > median) {
        hash = hash or (1L shl (i - 1))
    }
}
```
`coeffs.size == 64` ⇒ `i ∈ [1, 63]` ⇒ `1L shl (i-1)` 最大 `shl 62` ⇒ **bit 63 永远为 0**，与 `:59-60` 注释声称的「keeping the full 64-bit representation」不符。而 `PerceptualHash.kt:124-127` 的 `similarityPercent` 按 64 分母计算 ⇒ **相似度系统性虚高约 1.6%**。
另：`:39` 的 32×32 缩放用 `Bitmap.createScaledBitmap(..., true)` 双线性，缩略图路径与全图路径可能得到不同哈希。

**问题 D：Tab2 的 DINOv2 兜底失效。**
`SeriesClusterDetector.kt:49-59`
```kotlin
fun isExactDuplicate(aspectA: Float, aspectB: Float, phashDistance: Int, dinoCosine: Float? = null): Boolean {
    if (aspectA <= 0f || aspectB <= 0f) return false
    val aspectDiff = kotlin.math.abs(aspectA - aspectB) / maxOf(aspectA, aspectB)
    if (aspectDiff > 0.02f || phashDistance > 2) return false
    return dinoCosine == null || dinoCosine >= 0.985f
}
```
`SimilarMediaSheet.kt:106-113` **未传 `dinoCosine`** ⇒ `dinoCosine == null` ⇒ `return true` ⇒ **0.985 余弦层恒真，Tab2 退化为「pHash ≤ 2 + 画幅 ≤ 2%」**。另 `aspectOf` 在 width/height == 0（外链图）时返回 0f，`:55` 直接 `return false` 静默丢弃。

**问题 E：第三条误判通道（4×4 块均值太粗）。**
`MediaRepository.kt:4428-4433` 用 `AiFeatureCodec.strictBlockExactMatch`，其实现 `AiFeatureCodec.kt:349-363`
```kotlin
for (cellIdx in 0 until 16) {
    val lumaDiff = abs((a[2 + cellIdx].toInt() and 0xFF) - (b[2 + cellIdx].toInt() and 0xFF))
    if (lumaDiff > 12) return false
    ...
    if (dr > 14 || dg > 14 || db > 14) return false
}
val dHashA = readLongLE(a, 66)
val dHashB = readLongLE(b, 66)
return java.lang.Long.bitCount(dHashA xor dHashB) <= 1
```
`blockHash` 只有 4×4 = 16 块均值（`AiFeatureCodec.kt:190-263`）⇒ **占单块 < 10% 的改动，块均值变化常 < 12** ⇒ 通过阈值 ⇒ 被判「完全相同」，而 `GallerySheets.kt:806-815` 提供「清理本组」。

**问题 F：缺「解码后像素规范化哈希」层。**
`contentHash` 算在**压缩前原始字节**上（`MediaRepository.kt:788`，digest 在 `tryCompressImageToWebp` 之前）⇒ 同一张图的 JPG / WebP / 不同压缩率副本 `contentHash` 不同 ⇒ 落到 pHash 路径。**当前没有任何一层能识别「解码后像素完全一致」**。

#### 修复方向（按优先级）
1. **断开「相似 → 删除」链路（P0）**。`ViewerScreen.kt:1771-1872` 的「相似画面比对」对话框**移除 `moveToTrash` 按钮**，只保留「统一建文件夹收纳」（问题 5）与「并入已有收藏夹」。任何删除入口必须走 `contentHash` 相等或新增的像素哈希相等。
2. **新增解码后像素哈希精确层（P0）**。`MediaEntity` 加 `pixelHash: String?` 字段 + `Index("pixelHash")` + `Migration(12, 13)`；计算方式：解码 → 固定 256×256 → 逐像素 ARGB 的 SHA-256（与 `contentHash` 一并入库）。查重判定改为 `contentHash 相等 || pixelHash 相等`，**其余一律不判重**。
3. **pHash 阈值收紧 + 叠加严格层（P1）**。`MediaRepository.kt:4406` 的 `strictMaxPHash` 从 `minOf(maxDistance, 1)` 改为 `0`（要求 pHash 完全一致），同时强制 `strictBlockExactMatch` 与画幅差 ≤ 1%；`PerceptualHash.kt:18` 的 `DEFAULT_SIMILAR_MAX_DISTANCE = 8` 仅用于「相似推荐」，**不得用于任何删除决策**。
4. **补传 `dinoCosine`（P1）**。`SimilarMediaSheet.kt:106-113` 传入 `aiFeatures[a.id]?.dinov2Vec` 与 `b` 的 `cosineFloat16Pair`，让 0.985 层真正生效。
5. **修 pHash bit 63（P1）**。`PerceptualHash.kt:99` 改为 `for (i in 0 until coeffs.size)` 并单独处理 DC，或把 `similarityPercent` 的分母从 64 改为 63。注意：这会改变所有存量 `perceptualHash` 的语义，**必须配合一次全库重算 + 迁移脚本**，否则新旧哈希不可比。
6. **补测试钉死红线（P0）**。「同构图局部改动」的差分图对**绝不出现在任何可删除列表里** —— 这条必须有单测。

#### 顺带发现的相关缺陷
- `AiFeatureCodec.kt:19,22` 的常量已腐化：
  ```kotlin
  const val SIGLIP_DIM = 512
  const val DINOV2_DIM = 384
  ```
  而 v1.2.9 实际写入的是 `emb_sem` **768 维**、`emb_vis` **1024 维**（`AutoTagger.kt:2151-2155` `runSiglipVision = runMainEmbedding(bitmap)?.first` / `runDinoVision = ?.second`；`AutoTagger.kt:2158-2179` 一次前向读 `emb_sem` / `emb_vis`，输入 `longArrayOf(1, 3, 448, 448)`）。⇒ 任何按这两个常量做长度校验的代码都会误判。
- `AiFeatureCodec.kt:80` `cosineFloat16Pair` 长度不等 `return 0f`；`:62` `cosineFloat16VsFloat` 维度不匹配也 `return 0f` ⇒ 旧库 512/384 与新库 768/1024 混存时**相似/查重静默降级且行为不可见**。`:88-93` 对已归一化向量仍重算 norm（冗余）。`:38-46` Float16 只有 10 bit 有效位，窄阈值 0.985 附近会漂移。
- `MediaRepository.kt:4365-4366` 的 `mediaDao.allOnce()` + `allActiveAiFeatures()` 一次性全量入内存；`:4407-4434` **O(n²) 全库两两比较**（n = 10000 → 5×10⁷ 对），在 `Dispatchers.IO` 单线程串行。
- `SimilarMediaSheet.kt:101` `LaunchedEffect(target.id)` 的 key 只有 id ⇒ 新增/删除/回收/重打标后结果不刷新；`ViewerScreen.kt:419-430` 的 `produceState` key 是 `(current?.id, currentPHash)`、`:406-416` 是 `contentHash` ⇒ **其他图被删除后相似组不重算，会展示已删除项**。
- 阈值硬编码散落 5 个文件：`PerceptualHash.kt:18`、`SeriesClusterDetector.kt:57`、`MediaRepository.kt:4406/4421`、`AiFeatureCodec.kt:353/358/362`、`MangaContinuityAnalyzer.kt:41-57`；`SettingsRepository` 无查重阈值配置项。
- `MediaRepository.kt:275-281` 的 `invalidateSeriesCache()` 有 22 处调用，但相似/查重查询**完全不经过** `cachedSeriesResult` / `cachedSiglipVectors`。
- `MediaRepository.kt:4370-4381` 精确组 `isExact = true` 与 `:4441-4464` 严格块匹配组（`similarityPercent` 用组内最大距离反算）语义不同，但 `GallerySheets.kt:787` 统一显示「相似 N%」，文案与判定不一致。
- `MediaRepository.kt:4469-4489` 的 `backfillPerceptualHashesIfNeeded` 从加密缩略图（≤ 448px `THUMB_MAX`）重算 pHash，与导入时 `decodeImageThumbnail` 路径不一致；`GalleryViewModel.kt:319` 的 backfill 启动后 1.2s 静默执行，查重结果不完整且无提示。
- `PerceptualHashTest.kt:11-19` 只有合成余弦图案，**无「同构图局部改动」差分图对用例**，也未测 bit 63 偏差；`P1ExperienceRulesTest.kt:83-92` 未覆盖 `dinoCosine = null` 路径；`scanAllDuplicateGroups` / `findSimilarMedia` / `SimilarMediaSheet` / `ViewerScreen` 相似对话框**全无端到端测试**。

#### 验收标准
- 拿一组「同构图换表情」的差分图：任何入口都**不出现删除按钮**，只出现「建文件夹 / 并入收藏夹」。
- 拿两张同图不同压缩率的副本：被判为重复且可清理。
- 单测覆盖以上两条。

---

### 问题 7｜套图差分归档：识别极慢、同文件夹图片被重复识别、范围应只限漫画/套图/差分

#### 7.1 识别极慢

##### 根因 1：持久化回放根本没接上
`app/src/main/java/com/pictag/app/data/MediaRepository.kt:2322-2337` 确实把结果落库了：
```kotlin
// #3：把识别结果落库（v11），下次进入「套图归档」可以直接回放，不必全库重算。
val now = System.currentTimeMillis()
albumDao.upsertSeriesGroups(detected.map { c -> SeriesGroupEntity(...) })
```
`app/src/main/java/com/pictag/app/data/AlbumDao.kt:78-91` 定义了完整的读写接口：
```kotlin
@Insert(onConflict = OnConflictStrategy.REPLACE)
suspend fun upsertSeriesGroups(groups: List<SeriesGroupEntity>)
@Query("SELECT * FROM series_groups ORDER BY detectedAt DESC")
suspend fun allSeriesGroupsOnce(): List<SeriesGroupEntity>
@Query("SELECT * FROM series_groups WHERE signature = :signature LIMIT 1")
suspend fun findSeriesGroup(signature: String): SeriesGroupEntity?
@Query("UPDATE series_groups SET albumId = :albumId WHERE signature = :signature")
suspend fun bindSeriesGroupToAlbum(signature: String, albumId: Long)
```
`MediaRepository.kt:2041-2051` 也包了 `persistSeriesGroups` / `loadSeriesGroups` / `bindSeriesGroup` —— **但这三个函数全工程无任何调用方**（只有 `:2324` 的 `upsertSeriesGroups` 被调）。⇒ **每次都全量重算，「回放」是死代码**。

##### 根因 2：缓存 key 必然失效
`MediaRepository.kt:2303-2312`
```kotlin
val allMedia = mediaDao.allOnce()
val albums = albumDao.allAlbumsWithItemsOnce()
val maxTs = allMedia.maxOfOrNull { maxOf(it.importedAt, it.tagsUpdatedAt, it.collectionsUpdatedAt) } ?: 0L
val albumSig = albums.joinToString(";") { row ->
    "${row.album.id}:${row.items.size}:${row.album.clusterKind.orEmpty()}"
}
val key = "${allMedia.size}:$maxTs:${albums.size}:$albumSig:${ignoredSignatures.sorted().joinToString("|")}"
if (!forceRefresh) {
    cachedSeriesResult?.takeIf { it.signatureKey == key }?.let { return@withContext it.candidates }
}
```
`maxTs` 取 `maxOf(importedAt, tagsUpdatedAt, collectionsUpdatedAt)` ⇒ **任何一次打标（`tagsUpdatedAt` 变）、任何一次收藏夹变动（`collectionsUpdatedAt` 变）、任何一次导入**都让 key 失效；`albumSig` 含全部相册的 `id:size:clusterKind` ⇒ 任何相册增删/成员变化也失效。⇒ 缓存几乎从不命中。

##### 根因 3：入口在 App 启动时就跑，且被四个依赖触发
`app/src/main/java/com/pictag/app/ui/PicTagApp.kt:367-375`
```kotlin
val seriesCandidateCount by produceState(
    initialValue = 0,
    isDecoyMode,
    settings.ignoredSeriesSignatures,
    albumRows.size,
    vaultStats.totalCount,
) {
    value = if (isDecoyMode) 0 else viewModel.scanSeriesClusters(settings.ignoredSeriesSignatures).size
}
```
⇒ **每次相册数量变化、每次图库总数变化、每次忽略列表变化，都触发一次全量重扫**（而且是为了算一个徽标数字）。用户进入归档页时还要再扫一次（`SeriesOrganizerSheet.kt:106-108`）。

##### 根因 4：O(n²) 全库两两配对
`app/src/main/java/com/pictag/app/data/SeriesClusterDetector.kt:406-429`
```kotlin
val pool = deduplicateByContentHash(images)
if (pool.size >= 2) {
    val n = pool.size
    ...
    for (i in 0 until n) {
        val a = pool[i]
        ...
        for (j in i + 1 until n) {
            val b = pool[j]
```
**每一对**都要算（`:436-468`）：画幅兼容 2 次、pHash 汉明、`maskedBlockSimilarity`、`localDiffSignatureScore`、**768 维 Float16 余弦**、**1024 维 Float16 余弦**、`sparseCosine`（或 tagJaccard）、`mangaTagHits` 两次。n = 10000 ⇒ **5×10⁷ 对 × 每对数千次浮点运算，单线程串行**。

##### 根因 5：像素校验阶段每次都重新解码
`MediaRepository.kt:2354-2368`
```kotlin
private suspend fun verifyAndRefineClusters(...): List<SeriesClusterCandidate> {
    if (rawCandidates.isEmpty()) return emptyList()
    val pixelCache = HashMap<Long, Triple<IntArray, Int, Int>>()

    suspend fun loadPixels192(entity: MediaEntity): Triple<IntArray, Int, Int>? {
        pixelCache[entity.id]?.let { return it }
        val bmp = runCatching { loadFullImage(entity, maxSize = 192) }.getOrNull() ?: return null
        val px = IntArray(bmp.width * bmp.height)
        bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        return Triple(px, bmp.width, bmp.height).also { pixelCache[entity.id] = it }
    }
```
`pixelCache` 是**函数局部变量**，扫描结束即丢弃 ⇒ 下次扫描全部重新解码。`MediaRepository.kt:2378/2387/2417` 对 VISUAL_ALT 候选逐张解码，`:2476-2489` 的 `refineMangaContinuity` 还要为相邻对再解码。`:2373` 的降级 `if (idx >= 60 && !candidate.isFilenameMatched) continue` 只是丢弃候选，**不能减少前 60 组的解码量**。

##### 根因 6：全量读入内存
`mediaDao.allOnce()`（全部媒体行）+ `albumDao.allAlbumsWithItemsOnce()`（全部相册 × 全部成员，带 `@Relation`）+ `mediaDao.allActiveAiFeatures()`（全部向量，768 维 Float16 = 1536 B/条 + 1024 维 = 2048 B/条）。`SeriesClusterDetector.kt:189-197` 再建 `albumMembersByAlbum` / `albumsByMediaId` 两张全量 Map，`:250-252` 建 `tagCache` 全量标签集合。

##### 修复方向
1. **接通回放**：`scanSeriesClusters` 先读 `albumDao.allSeriesGroupsOnce()`，若 signature 与成员集合均未变化（`allMedia.size` + `maxTs` 未变）就直接回放，只对**新增/变更的成员**增量重算。`persistSeriesGroups` / `loadSeriesGroups` / `bindSeriesGroup` 接入实际调用。
2. **缓存 key 降敏**：把 `maxTs` 里的 `tagsUpdatedAt` / `collectionsUpdatedAt` 换成「只对 `media` 表的 `perceptualHash` / `width` / `height` / `displayName` 变更敏感」的哈希；`albumSig` 改为只含「相册成员集合的哈希」而非全部相册。
3. **徽标不重扫**：`PicTagApp.kt:367-375` 的 `produceState` 改为读已缓存的 `series_groups` 计数（`SELECT COUNT(*) FROM series_groups WHERE albumId IS NULL`），不再触发 `scanSeriesClusters`。
4. **O(n²) 降维**：Dimension 2 先按「画幅 + pHash 高 16 bit」分桶，只在桶内两两配对；`maskedBlockSimilarity` / `localDiffSignatureScore` 只在 pHash 汉明 ≤ 24 时才计算；768/1024 维余弦改为先用 512-bit 二值投影粗筛 Top-200 再精确重排。
5. **像素缓存持久化**：`pixelCache` 提到 `MediaRepository` 成员变量（LRU，上限按内存预算），或把 `verifyAndRefineClusters` 的结果（8×8 前景差分、接缝命中、沟槽率）落库到 `media_ai_features` 的新列，避免重复解码。
6. **并行化**：`verifyAndRefineClusters` 的候选间无依赖，可 `withContext(Dispatchers.Default)` + `async` 并行（注意 `loadFullImage` 的 LruCache 线程安全）。

#### 7.2 已经是同一个差分/漫画文件夹里的图片仍被重复识别

##### 根因 1：判定是「全等」而非「覆盖」
`SeriesClusterDetector.kt:199-200`
```kotlin
fun alreadyGroupedInOneAlbum(memberIds: Collection<Long>): Boolean =
    albumMembersByAlbum.values.any { it.containsAll(memberIds) }
```
要求**存在某个相册包含全部成员**。只要组的成员集合与任何单个相册都不完全一致，就判定为「未归档」：
- **跨夹组合**：Dimension 2 的 mutual-kNN 可能产出「A 夹 3 张 + B 夹 2 张 + 新导入 1 张」的组，`containsAll` 对任何单个相册都 false ⇒ 重复出现，且 `findBestTargetAlbum`（`:202-210`）会返回成员最多的那个相册，UI 就显示「并入『A』」⇒ **观感就是「已经在一个文件夹里的图又被识别了一次」**。
- **部分归档**：只归档了组内一部分（用户手动取消勾选过成员）。
- **成员被移入回收站**：`:190` 的 `albumMembersByAlbum` 只取 `trashedAt == 0L` 的成员 ⇒ 归档后若有成员进回收站，整组重新出现。
- **kind 变更导致 signature 变化**：`buildSignature`（`:932-933`）把 kind 编进 signature：
  ```kotlin
  private fun buildSignature(kind: SeriesClusterKind, ids: List<Long>): String =
      "${kind.name}:${ids.sorted().joinToString(",")}"
  ```
  而 `MediaRepository.kt:2543-2558` 的 `refineMangaContinuity` 会**改 kind**（seam 命中 → VERTICAL_MANGA / FILENAME_SERIES；fineDiff 命中 → VISUAL_ALT）。⇒ 归档前后 signature 可能不同，`ignoredSignatures`（`SettingsRepository.kt:53`）匹配不上。

##### 根因 2：`AlbumEntity.clusterKind` / `collapseInGallery` 不参与判定
`SeriesClusterDetector.kt:189-210` 的「已归档」判定**完全不看** `AlbumEntity.clusterKind` 与 `collapseInGallery`。`GalleryViewModel.kt:1583-1588` 的 `updateAlbumClusterMeta` 写入后也阻止不了下次再识别。`MediaRepository.kt:2306-2308` 的 `albumSig` 虽然含 `clusterKind`，但那只影响缓存 key，不影响候选过滤。

##### 根因 3：`series_groups.albumId` 从未被用于过滤
`AlbumDao.kt:87-88` 的 `bindSeriesGroupToAlbum` 与 `MediaRepository.kt:2049-2051` 的 `bindSeriesGroup` 都**无人调用**。归档成功后 `series_groups.albumId` 恒为 null（`MediaRepository.kt:2329` 写的是 `c.targetExistingAlbum?.id`，归档前通常为 null）。

##### 修复方向
1. **判定改为「覆盖率」**：
   ```kotlin
   fun archivedCoverage(memberIds: Collection<Long>): Float {
       if (memberIds.isEmpty()) return 0f
       val best = albumMembersByAlbum.values.maxOfOrNull { album ->
           memberIds.count { it in album }
       } ?: 0
       return best.toFloat() / memberIds.size
   }
   ```
   覆盖率 ≥ 1.0（全部在同一个夹）或 ≥ 0.8 且剩余成员 < 2 时**直接跳过该候选**。
2. **候选里剔除已归档成员**：把 `items` 过滤为「未归档的成员」，`targetExistingAlbum` 指向覆盖率最高的相册，UI 只对剩余成员建夹/并入。
3. **signature 去掉 kind**：`buildSignature` 改为只由排序后的 id 组成（kind 作为字段而非 key 的一部分），避免 `refineMangaContinuity` 改 kind 后 signature 漂移。
4. **接入 `bindSeriesGroup`**：归档成功后 `albumDao.bindSeriesGroupToAlbum(signature, albumId)`，扫描时先读 `series_groups` 过滤 `albumId != null` 的 signature。
5. **`albumMembersByAlbum` 保留回收站成员**用于「已归档」判定（另设一份 active 集合用于建夹）。

#### 7.3 范围错误：只应识别漫画/套图/差分三类

##### 现状：枚举有 4 类，UI 默认展示全部
`SeriesClusterDetector.kt:8-13`
```kotlin
enum class SeriesClusterKind(val label: String, val badge: String) {
    FILENAME_SERIES("漫画 / 页码序列", "页码序列"),
    VISUAL_ALT("视觉差分 / 变体", "视觉差分"),
    VERTICAL_MANGA("条漫 / 上下漫画", "上下漫画"),
    SEQUENTIAL_SET("连续套图 / 分镜", "连续套图"),
}
```
UI 侧 `ui/SeriesOrganizerSheet.kt:188` 用 `SeriesClusterKind.entries.forEach` 展示**全部 4 类**，默认 `filterKind = null`（「全部」，`:184-187`）。4 类本身都在「漫画/套图/差分」范围内，**真正的问题是 detector 产出了不属于这三类的东西**：

##### 误报通道 1：弱文件名规则把「编号作品」当页码序列
`SeriesClusterDetector.kt:315-327`
```kotlin
TRAILING_NUM_PATTERN.matchEntire(base)?.let { m ->
    val stem = m.groupValues[1].trim('_', '-', ' ')
    val lower = stem.lowercase()
    val num = m.groupValues[2].toIntOrNull()
    val looksLikeDateOrCamera = lower in GENERIC_STEMS || lower.all { it.isDigit() } ||
        HEX_OR_UUID_STEM_PATTERN.matches(stem) ||
        Regex("""^(?:img|vid|pxl|dsc|screenshot|screen_?shot|screen_?cap|mmexport|wx)[_\-\s]?\d*$""",
            RegexOption.IGNORE_CASE).matches(stem)
    if (stem.length >= 2 && !looksLikeDateOrCamera && num != null) {
        return NameKey(stem, isStrong = false, pageNum = num)
    }
}
```
`:341-353` 对弱规则的准入只有「≥3 张 + 页码数 ≥ 3 + 跨度 ≤ 张数」：
```kotlin
if (!strong) {
    val nums = entries.mapNotNull { it.second.pageNum }.distinct()
    ...
    if (!consecutiveVertical2) {
        if (deduped.size < 3) return@forEach
        if (nums.size < 3) return@forEach
        val span = (nums.max() - nums.min())
        if (span > deduped.size) return@forEach
    }
}
```
⇒ **同一画师的 `作品_1 / 作品_2 / 作品_3` 三张独立插画会被识别成「漫画/页码序列」**（`SeriesClusterDetector.kt:382` → `FILENAME_SERIES`，`reason = "同前缀 / 页码规律 · 共 N 张"`）。

##### 误报通道 2：SEQUENTIAL_SET 的准入门过松
`MediaRepository.kt:2562-2571`（铁律 3）
```kotlin
if (!candidate.isFilenameMatched) {
    val passed = when (candidate.kind) {
        SeriesClusterKind.VERTICAL_MANGA ->
            avgMangaScore >= 0.45f || avgGutter >= 0.03f || anyMangaTags
        SeriesClusterKind.SEQUENTIAL_SET ->
            avgMangaScore >= 0.42f || (bigChanges >= 1 && anyMangaTags)
        else -> true
    }
    if (!passed) return null
}
```
`SEQUENTIAL_SET` 只要「有一次构图变化 + 命中任意一个漫画标签」就放行 ⇒ **同画师同角色的不同插画会被识别成「连续套图」**（`SeriesClusterDetector.kt:667`，`reason = "画风/分镜/标签高度一致"`）。

##### 误报通道 3：单图条漫硬规则把竖屏长图当条漫
`SeriesClusterDetector.kt:693-714`
```kotlin
val standaloneWebtoons = deduplicateByContentHash(
    images.filter { it.id !in claimedIds && isWebtoonAspect(it) && !isLikelyScreenshot(it) },
)...
for (item in standaloneWebtoons) {
    val ids = listOf(item.id)
    val sig = buildSignature(SeriesClusterKind.VERTICAL_MANGA, ids)
    ...
    candidates += SeriesClusterCandidate(
        signature = sig, kind = SeriesClusterKind.VERTICAL_MANGA,
        reason = "单图长宽比 >= 2.2 · 条漫候选", items = listOf(item), ...)
}
```
`SeriesClusterDetector.kt:177`
```kotlin
internal const val WEBTOON_ASPECT_THRESHOLD = 2.2f
```
`MediaRepository.kt:2432-2436` 的确认条件里有 `aspect >= 3.2f` 这一条**无条件放行**：
```kotlin
val confirmed = scoreParts.score >= MangaContinuityAnalyzer.MANGA_SCORE_THRESHOLD ||
    (gutter >= 0.03f && aspect >= 2.2f) ||
    (hits >= 1 && aspect >= 2.2f) ||
    (textRatio >= 0.04f && aspect >= 2.2f) ||
    aspect >= 3.2f
```
⇒ **长截图、手机截长图、长海报（高宽比 ≥ 3.2）只要文件名不像截图（`isLikelyScreenshot` 只查名字），就会被识别成「条漫」**。

##### 修复方向
1. **UI 层默认只出三类**：`SeriesOrganizerSheet.kt:99` 的 `filterKind` 初值改为「只显示 `FILENAME_SERIES` / `VERTICAL_MANGA` / `SEQUENTIAL_SET` / `VISUAL_ALT` 中通过严格校验的」，并新增一个「仅看高置信度」开关；把误报率高的通道（弱文件名规则、单图纯长宽比规则）降级到「低置信度」分组，默认折叠。
2. **弱文件名规则收紧**：`SeriesClusterDetector.kt:341-353` 对 `isStrong = false` 的组，额外要求「相邻页 pHash 汉明距离 ≥ 14（即画面确实不同，是不同页）」或「命中漫画标签」，否则丢弃。
3. **SEQUENTIAL_SET 准入门收紧**：`MediaRepository.kt:2566-2567` 改为 `avgMangaScore >= 0.55f || (bigChanges >= 3 && anyMangaTags && avgGutter >= 0.02f)`。
4. **单图条漫去掉无条件放行**：`MediaRepository.kt:2436` 的 `aspect >= 3.2f` 改为 `aspect >= 3.2f && (gutter >= 0.01f || textRatio >= 0.02f)`；`isLikelyScreenshot` 除文件名外，增加「纯色留白占比」「分镜沟槽缺失」的像素判据。
5. **给每个候选打置信度**：`SeriesClusterCandidate` 增加 `confidence: Float`，UI 按置信度排序并默认只展示 ≥ 0.6 的。

#### 7.4 归档按钮有时点了没反应

##### 根因 1：「并入」按钮异步无回调，UI 立刻乐观移除
`ui/SeriesOrganizerSheet.kt:475-495`
```kotlin
PrismaticActionButton(
    text = "并入「${existing.name}」",
    enabled = orderedSelectedIds.isNotEmpty(),
    modifier = Modifier.weight(1f),
    onClick = {
        viewModel.addToAlbum(existing.id, orderedSelectedIds)
        viewModel.updateAlbumClusterMeta(existing.id, existing.clusterKind ?: cKind, true)
        viewModel.refineAlbumClusterTags(existing.id)
        batchChecked.remove(candidate.signature)
        candidates = candidates.filterNot { it.signature == candidate.signature }
        onCreatedOrMerged("已将 ${orderedSelectedIds.size} 项并入收藏夹「${existing.name}」并完成标签互校", existing.id)
    },
)
```
`GalleryViewModel.kt:1352-1355`
```kotlin
fun addToAlbum(albumId: Long, ids: List<Long>) {
    if (_decoyMode.value || ids.isEmpty()) return
    viewModelScope.launch(Dispatchers.IO) { repository.addToAlbum(albumId, ids) }
}
```
⇒ **三个写操作全是 fire-and-forget，UI 不等结果就移除条目并弹「成功」Toast**。若 DB 写失败（SQLCipher 写锁、`viewModelScope` 被取消），用户看到的是「Toast 弹了但刷新后又出现」；若 `viewModelScope` 在 Activity 重建时被取消，则**完全没反应**。
另外 `candidate.targetExistingAlbum` 是**扫描那一刻**算出来的（`SeriesClusterDetector.kt:397/687/711`），扫描后相册被删/改名，UI 仍拿着旧 id。

##### 根因 2：「另建新夹」的回调可能永不触发
`SeriesOrganizerSheet.kt:496-521`
```kotlin
OutlinedButton(
    enabled = orderedSelectedIds.size >= minIds && folderName.isNotBlank(),
    shape = CircleShape,
    onClick = {
        val targetName = folderName.trim()
        viewModel.createAlbumWithItems(
            name = targetName, orderedIds = orderedSelectedIds,
            readMode = cReadMode, clusterKind = cKind, collapseInGallery = true,
        ) { createdId ->
            if (createdId != null) { viewModel.refineAlbumClusterTags(createdId) }
            batchChecked.remove(candidate.signature)
            candidates = candidates.filterNot { it.signature == candidate.signature }
            onCreatedOrMerged("已新建收藏夹「$targetName」(${orderedSelectedIds.size} 项)", createdId)
        }
    },
) { Text("另建新夹") }
```
`GalleryViewModel.kt:1547-1559`
```kotlin
viewModelScope.launch {
    val albumId = withContext(Dispatchers.IO) {
        repository.createAlbumWithItems(...)
    }
    onCreated(albumId)
}
```
⇒ `onCreated` 在 `viewModelScope` 协程里。**弹层关闭 / Activity 重建 → `viewModelScope` 取消 → 回调永不触发** → `batchChecked.remove` / `candidates.filterNot` / Toast 全部不执行 ⇒ **点了完全没反应**。`createdId == null`（空名/失败）时也**没有任何错误提示**。

##### 根因 3：批量建夹后立刻全量重扫
`SeriesOrganizerSheet.kt:624-642`
```kotlin
scope.launch {
    batchCreating = true
    try {
        val result = viewModel.createAlbumsBatch(requests)
        result.completedSignatures.forEach { sig -> ... }
        candidates = candidates.filterNot { it.signature in result.completedSignatures }
        refreshNonce++
        onCreatedOrMerged("已一次性完成 ${result.completedSignatures.size} 组收纳建夹", null)
    } finally {
        batchCreating = false
    }
}
```
`refreshNonce++` 触发 `SeriesOrganizerSheet.kt:106-108` 的
```kotlin
LaunchedEffect(refreshNonce, ignoredSignatures) {
    loading = true
    val raw = viewModel.scanSeriesClusters(ignoredSignatures, forceRefresh = refreshNonce > 0)
```
⇒ **归档后立刻全量重扫（`forceRefresh = true` 绕过缓存）**，这既是「慢」的一部分，也造成「刚归档又出现」的观感。

##### 根因 4：并入已有相册时徽标不更新
`PicTagApp.kt:367-375` 的 `produceState` 依赖 `albumRows.size`；「并入已有相册」时相册数量不变 ⇒ 徽标数字不更新，但列表里的 candidates 已被手动 filter 掉 ⇒ **UI 与 DB 状态不一致**。

##### 根因 5：按钮 `enabled` 条件易被忽略
`SeriesOrganizerSheet.kt:464` 的 `minIds`（`VERTICAL_MANGA` 为 1，其余为 2）、`:497` 的 `folderName.isNotBlank()` ⇒ 用户取消勾选成员或清空名称后按钮变灰，但**没有任何提示说明为什么不可点**。

##### 修复方向
1. **写操作改为 `suspend` + 结果驱动**：`GalleryViewModel.addToAlbum` / `createAlbumWithItems` 返回 `Long?` / `Boolean`，UI 用 `rememberCoroutineScope().launch { ... }` 等待结果，成功才移除条目、失败弹错误 Toast。
2. **回调移出 `viewModelScope`**：归档写操作放 `TaggingRuntime.scope`（进程级）或用 `NonCancellable` 收尾，保证弹层关闭后仍能完成并回写结果。
3. **`createdId == null` 必须有提示**：明确区分「重名复用旧夹（返回旧 id）」与「失败（null）」，后者弹「建夹失败：名称为空或数据库写入异常」。
4. **按钮不可点时给原因**：`enabled = false` 时在按钮下方显示「需至少选 N 张」/「请输入收藏夹名称」。
5. **归档后不要立刻 `forceRefresh`**：`refreshNonce++` 改为「只对本次变更的 signature 做增量校验」，或先读 `series_groups` 回放；全量重扫只在用户手动点「重新扫描」时执行。
6. **按钮防重复点击**：`SeriesOrganizerSheet.kt:94` 的 `batchCreating` 只保护批量按钮，**单组按钮无防重** ⇒ 连点会重复建夹/重复 link。给单组按钮加 `submitting` 状态。

#### 验收标准
- 1000 张图库：首次扫描 < 5s（分桶后），二次进入 < 300ms（回放）。
- 已归档 10 组后再扫描：候选数为 0。
- 只出现漫画 / 条漫 / 套图 / 差分；「同画师三张独立插画」「长截图」「竖屏长海报」不出现在候选里。
- 点「并入」/「另建新夹」：300ms 内有可见反馈；成功则条目消失 + Toast；失败则有明确错误提示；弹层关闭后操作仍能完成。

---

### 问题 8｜（合并进问题 3/4）停止打标后莫名其妙把整个软件退了

已在问题 3 / 问题 4 完整覆盖。核心修复：worker 未终止时不得 close OrtSession、通知动作改 `getForegroundService`、会话状态统一一把锁、`onTrimMemory` 用 in-flight 计数判断。

---

### 问题 9｜后台打标时通知栏「一跳一跳」，每打标完一张闪一下

#### 现状：防闪烁配置本身是对的
`TaggingService.kt:140-142` 固定通知 id `NOTIFICATION_ID = 4102`、通道 `pictag_tagging_v4`；`:290-299` 通道 `IMPORTANCE_LOW` + `setShowBadge(false)` + `enableVibration(false)` + `setSound(null, null)`；`:430-435` `setOngoing(true)` + `setOnlyAlertOnce(true)` + `setSilent(true)` + `PRIORITY_LOW`。

#### 真正原因：服务被反复销毁/重建，通知被 REMOVE 再 ADD
`GalleryViewModel.kt:818` 每批 `TaggingService.start(getApplication())` → `TaggingService.kt:61-70` 再次 `ServiceCompat.startForeground(...)`；`GalleryViewModel.kt:1034` 每批 `finally { runCatching { TaggingService.stop(getApplication()) } }` → `TaggingService.kt:87` `stopForeground(STOP_FOREGROUND_REMOVE)`。
⇒ **导入链路每 8 张一个来回，通知「消失 → 出现」**。

#### 放大因素 1：每批重置高水位
`TaggingService.kt:189-196` 的 `resetSessionState()` 把 `highWaterPercent = 0` / `hasEnteredDeterminate = false` / `lastSnapshot = null` ⇒ 标题回到 `:333` 的「正在准备打标」，进度条回到 `:321` 的 `indeterminate = !paused && effectivePreparing`。

#### 放大因素 2：每张图结束强制刷新
`MediaRepository.kt:3232-3242` 每张结束发一条 `stage = "已完成第一阶段识别"`；`GalleryViewModel.kt:886` 的节流：
```kotlin
val due = lastNotifyAt == 0L || phaseChanged || failedChanged || isFinal ||
    (now - lastNotifyAt >= 1_500L)
```
`lastNotifyAt` 是 `runTagging` 的**局部变量**（`:836`），**每批归零** ⇒ 每批第一张必刷。

#### 放大因素 3：去重失效
`TaggingService.kt:254-256`
```kotlin
if (snapshot == lastSnapshot) {
    return@runCatching
}
lastSnapshot = snapshot
```
`lastSnapshot` 刚被 `clearSessionState()` 置 null ⇒ 去重在批边界必然失效。

#### 放大因素 4：`setWhen` 每批变化
`TaggingService.kt:428`
```kotlin
.setWhen(if (sessionWhenMs > 0L) sessionWhenMs else System.currentTimeMillis())
```
`sessionWhenMs` 每批被重置为新时间戳 ⇒ SystemUI 会重排/重插卡片。

#### 修复方向
1. `TaggingService.start()` 改幂等（`if (activeInstance != null) return`），会话状态迁到 `TaggingRuntime`。
2. `runTagging` 的 `finally` 只在**队列真正空**（`TaggingRuntime.activeSessions == 0`）时才 `TaggingService.stop()`。
3. 通知节流移到 `TaggingService` 伴生对象做**全局 1.5s**，去掉 `lastNotifyAt == 0L` 的强制刷新。
4. 去掉 `setWhen`，固定 `setWhen(0)` + `setShowWhen(false)`。
5. 删除或静音 `MediaRepository.kt:3232-3242` 每张结束的那条进度。

#### 验收标准
- 连续打标 50 张：通知栏卡片**不消失、不重排**，`adb shell dumpsys notification` 显示同一条 `id=4102` 持续存在。

---

### 问题 10｜打标只应显示整批剩余时间，而不是每张图片的剩余时间和过程

#### 现状：ETA 已是整批口径，但有两个缺陷
`MediaRepository.kt:3210-3226`
```kotlin
val rest = pending.subList(processedCount, pending.size)
val perImage = if (imageDone > 0) imageCostMs.toDouble() / imageDone else 900.0
val perVideo = if (videoDone > 0) videoCostMs.toDouble() / videoDone else perImage * 10.0
val avgVideoDuration = if (videoDone > 0) videoDurationSum.toDouble() / videoDone else 0.0
val remainingMs = rest.sumOf {
    if (it.mediaType == "video") {
        if (avgVideoDuration > 0.0) {
            perVideo * ((it.durationMs ?: 0L).coerceAtLeast(1L) / avgVideoDuration).coerceIn(0.3, 4.0)
        } else perVideo
    } else perImage
}
lastEtaMs = if (rest.isNotEmpty()) (remainingMs * 1.08).toLong() + 2_000L else 0L
```
是**整批剩余**（按剩余列表逐项累加，图/视频分档），不是单图滑动窗口 —— 这点是对的。两个缺陷：

1. **`lastEtaMs` 只在一张结束后更新**（`:3226` 在循环体末尾）⇒ 一张慢图期间 ETA 是上一张的陈旧值，界面数字「冻住」然后突然跳变。
2. **第一张期间 `lastEtaMs == null`**，完全不显示。
3. **分母仍是当前 8 张批**（见问题 1），所以「整批」实际是「整小批」。

#### 单图过程信息的泄漏点（全部应删）
| 位置 | 内容 | 处置 |
|---|---|---|
| `MechaComponents.kt:1604-1610` `text = "剩余 ${state.etaText}"` | 整批 ETA | **保留** |
| `MechaComponents.kt:1640-1650` `detailText` 拼 `state.stage` + `state.currentFileName` | 单图过程 | **删除**，改为「正在处理第 N 张」 |
| `TaggingService.kt:346-355` `content` = `stage.ifBlank { "正在处理…" }` + `· 预计 $etaText` | 单图过程 | **删除**，只留整批 ETA |
| `TaggingService.kt:329-345` 标题里的 `$processed/$total` | 8 张批，误导 | 改为会话级 `N/M` |
| `GalleryViewModel.kt:862` `currentFileName = if (progress.phase == "prepare") "" else progress.fileName` | 单图文件名 | 置空 |

#### 修复方向
1. UI 与通知只输出「已处理 N / M」+ 百分比 + 「预计剩余 X分Y秒」。
2. **ETA 改会话级**：跨批累加 `imageCostMs` / `videoCostMs` / `videoDurationSum`，剩余集合用会话级全量 id 列表。
3. **慢图期间插值更新**：在 `report()`（`MediaRepository.kt:3036-3048`）里按「已用时 × 剩余张数」做一次插值，避免 ETA 冻结。
4. **第一张前给初始值**：`lastEtaMs` 初值设为 `pending.size * 900L`。

#### 验收标准
- 打标全程只显示「已处理 N/M · 剩余 X分Y秒」，不出现任何单图阶段名、文件名或单图剩余时间。
- ETA 在慢图期间仍平滑递减（每 1.5s 更新一次）。

---

## 2. 全量源码排查（打标 / 查重 / 套图之外的其余部分）

### 2.1 P0（会崩溃 / 丢数据 / 安全问题）

#### P0-1｜release 包用 debug 证书签名
`app/build.gradle.kts:37-47`
```kotlin
release {
    isMinifyEnabled = true
    isShrinkResources = true
    isDebuggable = false
    isJniDebugmable = false
    proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
    signingConfig = signingConfigs.getByName("debug")
}
```
生产 APK 用 Android SDK 自带 debug keystore 签名，**该私钥公开可获得** ⇒ 任何人可伪造「更新包」覆盖安装、读取应用数据。
**修复**：配置正式 keystore（`signingConfigs.create("release")` 读 `keystore.properties`，或从环境变量 / CI secret 注入），并把 debug 签名改成显式报错。

#### P0-2｜模型诊断与后台打标并发，共享推理状态被交叉覆盖
`GalleryViewModel.kt:1133-1148`
```kotlin
fun diagnoseLatest() {
    ...
    viewModelScope.launch {
        val result = repository.diagnose(latestId)   // 不持 TaggingRuntime.mutex
```
`AutoTagger.kt:253-255`（共享可变字段，仅 `@Volatile`，无互斥）
```kotlin
@Volatile private var lastStudentJtp: FloatArray = FloatArray(0)
@Volatile private var lastStudentGate: FloatArray = FloatArray(0)
@Volatile private var lastStudentAesthetic: Float = 0f
```
写点 `AutoTagger.kt:1763 / 1767 / 1780`（`runWdConvNext` 内），读点 `AutoTagger.kt:730 / 736 / 744 / 1158 / 1674`（R18 融合、A6 门控、TTA 决策）。诊断跑在 `viewModelScope` + IO，打标跑在 `TaggingRuntime.scope` + 独立 worker 线程，**两者无互斥** ⇒ 用户打标途中点「模型诊断」，诊断图的门控/美学/JTP 向量会覆盖正在打标那张的值 ⇒ **R18 误判、标签错配**。

另 `AutoTagger.kt:2144-2148` 的 `studentAestheticOf` 用「跑前跑后比大小」推断本次值：
```kotlin
val before = lastStudentAesthetic
runCatching { runWdConvNext(bitmap) }
return lastStudentAesthetic.takeIf { it != before } ?: before
```
连续两张美学分相同就返回上一张的分数。

**修复**：诊断入口改为 `TaggingRuntime.mutex.withLock { ... }`（或 `if (TaggingRuntime.isRunning())` 时拒绝/排队），并把 `lastStudent*` 改为随 `runWdConvNext` 返回的局部值而非实例字段。

#### P0-3｜首次启动主线程执行 Keystore 建密钥 + 同步 SharedPreferences 写
`PicTagApplication.kt:95-97`
```kotlin
private val database: AppDatabase by lazy {
    AppDatabase.open(appContext, crypto.databasePassphrase())
}
```
`GalleryViewModel.kt:118` 在 `init` 之前访问 `container.repository` → 触发 `repositoryLazy` → `database` lazy → `CryptoManager.databasePassphrase()`（`CryptoManager.kt:58-72`）：
```kotlin
@Synchronized
fun databasePassphrase(): ByteArray {
    val stored = prefs.getString(KEY_DB_PASSPHRASE, null)
    if (stored != null) return decrypt(Base64.decode(stored, Base64.NO_WRAP))
    ...
    prefs.edit().putString(...).commit()      // 同步落盘
```
首次运行还会走 `key()`（`CryptoManager.kt:415-442`）→ `KeyStore.load` + `KeyGenerator.generateKey()`（硬件 Keystore 常见 100–500ms）。**全部发生在主线程**。
**修复**：在 `PicTagApplication.onCreate` 用后台线程预热（`Thread { container.warmUp() }`），或让 `database` 改为 `suspend` 初始化并让 ViewModel 在 `viewModelScope.launch(Dispatchers.IO)` 里取。

#### P0-4｜裁剪保存可能 recycle 掉 LruCache 中的共享 Bitmap
`MediaRepository.kt:2153-2201`
```kotlin
val sourceBmp = loadFullImage(entity, maxSize = 4096) ?: return@withContext null   // LruCache 共享位图
val rotated = if (q != 0) Bitmap.createBitmap(...) else sourceBmp
...
cropped = Bitmap.createBitmap(rotated, px, py, pw, ph)
...
val thumbBmp = if (maxOf(croppedW, croppedH) > THUMB_MAX) scaleDown(cropped, THUMB_MAX) else cropped
val thumbBytes = compressThumbWebp(thumbBmp)      // 内部无条件 recycle
```
`MediaRepository.kt:4692-4697`
```kotlin
private fun compressThumbWebp(bitmap: Bitmap, quality: Int = 80): ByteArray {
    ...
    bitmap.recycle()
```
`scaleDown`（`:4713-4715`）在尺寸已达标时**返回原对象**。当裁剪矩形覆盖整图（`Bitmap.createBitmap` 在 x/y/宽高与源一致且无矩阵时返回源对象本身）且尺寸 ≤ 448 时，`thumbBmp === cropped === sourceBmp` ⇒ 把 `fullImageCache` 里那张位图 recycle 掉 ⇒ 任何仍持有它的 Compose `Image` 抛 `Canvas: trying to use a recycled bitmap`。`MediaRepository.kt:2364` 自己也注明「loadFullImage 返回的是 LruCache 共享位图，绝不能 recycle」。
**修复**：在 `cropImage` 开头对 `sourceBmp` 做一次 `scaleDownCopy`（`:4699`，该函数在尺寸达标时返回 `bitmap.copy(...)` 副本），全程只用副本。

### 2.2 P1（明显功能缺陷或性能问题）

| # | 问题 | 证据 | 修复方向 |
|---|---|---|---|
| P1-1 | `observeAlbums()` 全量 `@Relation` 常驻内存 | `AlbumDao.kt:17-19` `@Transaction @Query("SELECT * FROM albums ORDER BY createdAt ASC") fun observeAlbums(): Flow<List<AlbumWithItems>>`；`MediaEntity.kt:255-272` `AlbumWithItems` 带 `items: List<MediaEntity>`；`GalleryViewModel.kt:293-295` 长驻 collect；`PicTagApp.kt:250` 再转 `Album(itemIds=...)` ⇒ **所有相册的所有媒体行常驻内存**，且 `media` 表任意写操作都会重跑整条关系查询 | 拆成「相册列表」（不 join 媒体）+ 按需 `mediaIdsForAlbum`（`AlbumDao.kt:93-94` 已存在），主页堆叠只取 cover + 计数 |
| P1-2 | `existingImportKeys()` 全表进内存 | `MediaRepository.kt:532-541` 每次导入前 `mediaDao.allOnce()` 建 HashSet | 改成 SQL 聚合查询（`SELECT sourceUri, displayName, sizeBytes` 投影），或 `findBySourceUri` / 批量 IN 分块 |
| P1-3 | `findSimilarMedia` 每次打开查看器全表扫描 | `MediaRepository.kt:4335-4360` + `ViewerScreen.kt:419-430`（`produceState` 以 `currentPHash` 为 key 自动触发） | 加 `@Query` 按 pHash 高位前缀分桶预筛，或按 `(mediaId, phash)` 缓存 |
| P1-4 | `scanAllDuplicateGroups` O(n²) | `MediaRepository.kt:4407-4414` 双重循环 + 并查集。1 万张图 ≈ 5000 万次比较 | 先按 pHash 前 16 bit 分桶，只在桶内两两比较 |
| P1-5 | 导入挂在 `viewModelScope`，可被腰斩并遗留孤儿加密文件 | `GalleryViewModel.kt:609` `importJob = viewModelScope.launch { ... }`（打标已搬到 `TaggingRuntime.scope`，`:764`）。Activity finish 时 `viewModelScope` 取消 → 加密写入中途被取消；`commitImportedMedia`（`MediaRepository.kt:578`）的 `withContext(NonCancellable)` 只保护 insert 事务，不保护此前已写出的 `.bin`。`MediaRepository.kt:4491-4495` 的 `cleanupTempFiles` 只清 `cacheDir` 的 `full_/video_/tag_` 前缀，**不清理 `mediaDir` 孤儿** | 导入改到进程级 scope；启动时扫 `mediaDir` 删除不在 `media` 表中的文件 |
| P1-6 | `SimpleDateFormat` 跨线程共用 | `AppLogger.kt:30` 单例 `timeFormat`，`:110` 在调用线程上 `timeFormat.format(...)`。`log()` 会被主线程、打标 worker、logger 线程并发调用，`SimpleDateFormat` 非线程安全 ⇒ 时间戳错乱或 `ArrayIndexOutOfBoundsException` | 改 `DateTimeFormatter`（不可变、线程安全） |
| P1-7 | 日志写入用户图片文件名并镜像到外部目录 | `MediaRepository.kt:507` `AppLogger.import("error", "index=$index name=$displayName", e)`；`:3187` `tag_failed ... name=${entity.displayName}`；`:1669`。`AppLogger.kt:50-57` 把全部日志 `backfillMirrorLogs` 复制到 `getExternalFilesDir("logs")`，`:71` 还提供 `adbLogPath()` ⇒ 对一个**加密图库**来说这是隐私泄漏面 | 日志里 `displayName` 一律脱敏（只留扩展名/长度）；生产包去掉外部镜像（`if (BuildConfig.DEBUG)` 才启用） |
| P1-8 | 归档密码仅要求 4 位 | `VaultArchiveManager.kt:92` `require(password.length >= 4)`，而密钥派生强度完全依赖该密码（`:668-676` PBKDF2 210k 次）。4 位数字口令可在数秒内离线穷举 | 下限提到 8 位并做熵校验 |
| P1-9 | 归档导出 N+1 查询 | `VaultArchiveManager.kt:140-143`：`allMedia.forEach { e -> mediaDao.getMediaTags(e.id) }` | 加一条 `SELECT * FROM media_tag` 批量查询后 `groupBy` |
| P1-10 | `onTrimMemory` 在主线程同步 close ONNX Session | `PicTagApplication.kt:31-40` → `AutoTagger.releaseAuxSessionsOnly()` / `releaseAllSessions()`（`AutoTagger.kt:399-406 / 490-498`）→ `ManagedCloseable.requestClose()`（`:202-216`）在 `inFlight == 0` 时**同步执行 `session.close()`**。系统内存回调在主线程，释放数百 MB 内存映射会明显卡顿甚至 ANR | `requestClose` 改为把 `closeBlock` 投递到 `Dispatchers.IO` |
| P1-11 | 相册写入逐条 autocommit | `MediaRepository.kt:1387-1389`（`addToAlbum` 逐条 `albumDao.link`）、`:1409`；`:1266-1285`（`bulkTag` 每个 id 一个 `withTransaction`） | 改 `@Insert(onConflict = IGNORE) suspend fun linkAll(refs: List<AlbumMediaCrossRef>)` 并整体包一个 `database.withTransaction` |
| P1-12 | `AutoTagger.configure` 非 volatile 非同步 | `AutoTagger.kt:301-303` `this.options = options`，而 `options` 在 `tagImageUnlogged`（`:672/678/756` 等）被无锁读取，`createSessionFromBuffer`（`:1491-1498`）也读它。与 P0-2 的诊断并发叠加 | `@Volatile private var options`，并入 P0-2 的同一把锁 |
| P1-13 | `sourceUri` 无索引但被高频查询 | `MediaDao.kt:265-266` `findBySourceUri`，`MediaRepository.kt:658` 导入去重每次调用。schema 12 实测索引清单（`app/schemas/com.pictag.app.data.AppDatabase/12.json`）：`media` 表仅有 `takenAt / favorite / tagStatus / contentHash / trashedAt / needsReview / perceptualHash` 七个索引，**无 `sourceUri`、无 `mediaType`** | 加 `Index("sourceUri")` 并写一条 v12→v13 迁移 |

### 2.3 P2（可维护性 / 体验）

| # | 问题 | 证据 | 修复方向 |
|---|---|---|---|
| P2-1 | 混淆完全关闭 | `app/proguard-rules.pro:1` `-dontobfuscate`；`:12` `-keep class com.pictag.app.data.** { *; }`；`:61` `-keep class javax.crypto.** { *; }` ⇒ release 包类名/字符串全部可读，模型资产名、加密格式常量（`PTG3`、chunk size）一目了然 | 去掉 `-dontobfuscate`，把 `data` 包收敛为只 keep Room 实体/DAO 签名 |
| P2-2 | lint 不阻断 release | `app/build.gradle.kts:49-52` `checkReleaseBuilds = false; abortOnError = false` | 至少对 release 开启 `abortOnError = true`（先清掉存量告警） |
| P2-3 | 迁移测试漏 11→12 | `DatabaseMigrationTest.kt:80-91` 的 `openMigrated` 只 add 到 `MIGRATION_10_11`；`RoomMigrationV11Test.kt:79-89` 同样。`MIGRATION_11_12`（`AppDatabase.kt:279-295`，清空 `wdJtpSparse`）**零覆盖** | 两个测试都补上 `MIGRATION_11_12` 并断言 `wdJtpSparse IS NULL` |
| P2-4 | 死代码 Flow | `MediaRepository.kt:342-343` 的 `allMedia` / `favorites` 全工程无任何 `.allMedia` / `repository.favorites` 引用（已 grep 确认），每次构建仍生成 Room 查询实现 | 删除 |
| P2-5 | `setFavorite(mediaId, favorite)` 单条未切 IO | `MediaRepository.kt:1217-1219` 无 `withContext(Dispatchers.IO)`，而其多 id 版本（`:1221`）有 | 与其余调用约定统一 |
| P2-6 | PIN 哈希未与 Keystore 绑定 | `SettingsRepository.kt:321-326 / 490-498`：PIN 用 PBKDF2(150k) + 16B salt 存 DataStore 明文。绕过 app PIN 的人可直接读到 salt/hash 并暴力，媒体密钥本身不要求 PIN | 用 Keystore key 包一层 `pinHash`（或 `setUserAuthenticationRequired`） |
| P2-7 | 巨型 Composable | `GalleryScreen.kt:164-2093`（1930 行）、`CollectionsScreen.kt:168-2296`（2129 行）、`ViewerScreen.kt:181-2014`（1834 行）、`SettingsScreen.kt:159-1998`（1840 行）、`PicTagApp.kt:123-1726`（1604 行）。`GalleryScreen.kt:610` 还定义了嵌套 `@Composable fun HeaderBlock`（1484 行作用域内），`CollectionsScreen.kt:332` 有 1964 行作用域的 `startAlbumSelection` | 按「状态槽 / 事件回调 / 列表区」拆成 3–5 个子 Composable，并把回调收进 `remember` 化的 `UiActions` 对象以抑制重组 |
| P2-8 | 两处 `migrationMutex.withLock` 需确认是否嵌套 | `MediaRepository.kt:2775` 与 `:3724` 各自加锁，本次未能确认调用链是否嵌套；`Mutex` 不可重入，若存在嵌套即死锁 | 核实调用链，若嵌套则拆出无锁的内部函数 |

### 2.4 死代码与腐化清单（`AutoTagger.kt`）

| 位置 | 现状 | 处置 |
|---|---|---|
| `AutoTagger.kt:408-412` `ensureNudeLoaded()` | 直接 `return null`（注释：「v1.2.9：nudenet_640m 已移除，R18 初筛由 nsfw_mobilenet_v2 兜底」） | 真死代码，但 `TaggingGates.shouldRunNudeNet`（`:730`）仍在调用 ⇒ 保留调用点或一并删掉 `shouldRunNudeNet` 分支 |
| `AutoTagger.kt:353-356` `releaseHighSession()` | 空实现（注释：「Multi-Crop TTA shares Stage 1 ConvNeXt v3 session; nothing extra to release here」） | 真死代码；`MediaRepository.kt:3381` 与 `PicTagApplication.kt:101` 仍在调用 |
| `AutoTagger.kt:358-368` `ensureSiglipVisionOnly()` | 退化成只 `ensureLoaded` + 查 `wdSlot?.isActive`（注释：「semantic_vision_q8 已移除，语义向量改用主模型 emb_sem(768)」） | 保留但改名 `ensureMainModelReady`；调用方 `MediaRepository.kt:3304` |
| `AutoTagger.kt:370-380` `ensureJtp3Only()` | 同上退化 | 同上；调用方 `MediaRepository.kt:3349` |
| `AutoTagger.kt:1033-1041` `ensureDinoVisionOnly()` | 同上退化 | 同上；调用方 `MediaRepository.kt:3304` |
| `AutoTagger.kt:1032` 注释 | 「B2：视觉/差分向量改为复用主模型 emb_vis(1024)，不再单独加载 DINOv2-Small」——但函数名和字段名仍叫 `dino` | 命名全面重命名（`dinov2Vec` → `visVec`），避免后续误读 |
| `AutoTagger.kt:2130-2132` `runC4AnimeFace()` | 注释：「c4_anime_face 已移除，anime_head_yv11s 的 YOLOv11 解码尚未接入」——但 `anime_head_yv11s_q8.onnx`（9.35 MB）**仍在 assets 里被打包** | 要么接入 YOLOv11 解码，要么从 assets 移除省 9.35 MB |
| `AutoTagger.kt:1850-1859` `ensureCamieLoaded()` | 直接 `return false`（注释：「Camie 模型（GPL-3.0）已从 assets 移除，二级补标关闭」） | 但 `camie_pruned_tags.json`（1.2 MB）**仍在 assets**；`camieInput()`（`:1868-1903`）与 `fuseDanbooruScores()`（`:1912-...`）都是死代码 |
| `AutoTagger.kt:1906-1909` `runCamie()` | 直接 `return null` | 真死代码 |
| `AutoTagger.kt:2598-2600` `ASSET_JTP3 = "models/jtp3_hydra_q4.onnx"` | 该文件**不在 assets 中**（assets 只有 `student_v3_2_2_q8 / semantic_text_q8 / nsfw_mobilenet_v2 / c2_text_det_q8 / anime_head_yv11s_q8 / depth_anything_v2_small_q8` + translate/ + json/txt） | 常量指向不存在的文件；确认无人调用后删除 |
| `AutoTagger.kt:2589-2592` `ASSET_CAMIE_TAGS = "models/camie_pruned_tags.json"` | 文件在 assets 但无人读取（`ensureCamieLoaded` 已 return false） | 删除常量 + 从 assets 移除 |
| `AiFeatureCodec.kt:19,22` | `SIGLIP_DIM = 512` / `DINOV2_DIM = 384` 与实际 768 / 1024 矛盾（见问题 6） | 改为 768 / 1024 或删除常量 |
| `MediaRepository.kt:2041-2051` | `persistSeriesGroups` / `loadSeriesGroups` / `bindSeriesGroup` 无人调用（见问题 7.1） | 接入回放或删除 |
| `MediaRepository.kt:342-343` | `allMedia` / `favorites` Flow 无人订阅 | 删除 |

### 2.5 APK 体积与打包

`app/src/main/assets/models/` 实测清单（`noCompress += "onnx"`）：

| 文件 | 体积 | 是否仍被加载 | 处置建议 |
|---|---:|---|---|
| `student_v3_2_2_q8.onnx` | 131.83 MB | ✅ 主模型（`AutoTagger.kt:2572`） | 保留 |
| `semantic_text_q8.onnx` | 93.02 MB | ✅ 文本塔（`AutoTagger.kt:2594`） | 保留（或换 `arcana_mago_v1_q8.onnx` 36.23 MB） |
| `translate/ja_zh_decoder_q8.onnx` | 88.58 MB | ✅ 日中翻译（`MarianTranslator`） | 按需保留 |
| `translate/ja_zh_encoder_q8.onnx` | 82.20 MB | ✅ 同上 | 按需保留 |
| `depth_anything_v2_small_q8.onnx` | 26.02 MB | ✅ 深度（`DepthEstimator`） | 保留（3D 效果） |
| `c2_text_det_q8.onnx` | 11.82 MB | ✅ 文字检测（`AutoTagger.kt:2585`） | 保留 |
| `nsfw_mobilenet_v2.onnx` | 9.84 MB | ✅ A6（`AutoTagger.kt:2581`） | 保留 |
| `anime_head_yv11s_q8.onnx` | 9.35 MB | ❌ **代码未接入**（`AutoTagger.kt:2131` 注释明说「YOLOv11 解码尚未接入」） | **移除，立省 9.35 MB** |
| `taxonomy.json` | 3.99 MB | ✅ `TagCatalog` | 保留 |
| `camie_pruned_tags.json` | 1.20 MB | ❌ **无人读取**（`ensureCamieLoaded` return false） | **移除，立省 1.20 MB** |
| `translate/ja_vocab.json` 等 | ~6 MB | ✅ | 保留 |

**结论**：可直接移除 `anime_head_yv11s_q8.onnx` + `camie_pruned_tags.json` = **10.55 MB**，无功能影响。当前 release APK 501.11 MB。

`app/build.gradle.kts:58-60` 引用了 `com.google.mlkit:text-recognition:16.0.1` + `text-recognition-japanese:16.0.1`（Bundled OCR），但工程里已有自建 OCR 计划（V2 方案的 `aux_ocr_ppocrv4_mobile/`）⇒ **两条 OCR 链路并存**，需明确取舍。

### 2.6 工程化与构建

- `settings.gradle.kts` 的 `repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)` + 阿里云镜像（`maven.aliyun.com/repository/central`）⇒ 依赖来源分散，供应链面增大。
- `app/build.gradle.kts:60` 的 `testOptions.unitTests` 里硬编码 `robolectric.dependency.repo.url = https://maven.aliyun.com/repository/central`。
- `C:\PicTagWorkspace\PicTagAndroid` 是 v1.2.8 的**另一份副本**（`versionCode 128`），与 `C:\PicTagArchive\03-应用工程\PicTagAndroid`（v1.2.9）并存且**无 `.git`** ⇒ 极易改错工程。V2 方案里写的 `C:\PicTagWorkspace\PicTagAndroid` 路径正是这份旧副本。
- `C:\PicTagArchive` 根目录有 `.git`，但 `git status` 显示 `PicTagAndroid/` 下大量文件处于 `D`（已删除）状态 ⇒ **当前工作区源码未纳入版本管理**，无版本兜底。**任何修改前必须先 `git add` + `commit` 建立基线。**

---

## 3. 《V2 Upgrade Plan (2).md》与当前工程现状的差距对照

### 3.1 方案里引用的路径 / 资产在本机不存在

| 方案引用 | 本机实际情况 |
|---|---|
| `C:\Users\chx27\Desktop\pictag\arcana_wave2_release\`（Phase 0 要扫描 ONNX 契约） | **不存在**。`C:\Users\chx27\Desktop\pictag` 是指向 `C:\PicTagArchive` 的符号链接（ReparsePoint），其下无 `arcana_wave2_release` |
| `exports_wave2/*.tar.gz`（`wave2_final_summary.json` 里记录的 5 个 tarball） | **不存在**（`C:\PicTagArchive\exports_wave2` 无此目录） |
| `C:\PicTagWorkspace\PicTagAndroid`（Phase 0 要建 Git 备份分支） | 存在但是 **v1.2.8 旧副本且无 `.git`**，`git checkout -b backup/pre-arcana-v2` 会直接失败 |
| `aux_nsfw_marqo_384_q8.onnx`（方案 3.3.1） | **不存在**。`模型清单.md:58` 明写「方案中规划的 Marqo NSFW 本地暂无资产，待补」 |
| `arcana_index_binary512_proj.onnx` + `arcana_index_idf_22k.npy`（方案 2.1 / 3.2） | **不存在**。`项目总览.md:114` 明写「极速检索索引：未产出，本地不存在 binary512 投影与 IDF 权重资产」 |
| `arcana_fortuna_v2_side_adapter_q8.onnx`（方案 3.4） | **不存在**（`命运之轮-Fortuna-角色识别-待补/README.md` 为空目录）；`wave2_final_summary.json` 的 `fortuna_v2.json` 大小为 0 |

### 3.2 实际存在的 Wave2 资产（可直接落地）

| 资产 | 路径 | 体积 |
|---|---|---:|
| `arcana_matto_v2_1_q8.onnx` | `01-模型权重/自研塔罗模型/愚者-Matto-手机端轻量视觉/` | 30.7 MB |
| `arcana_matto_v2_1_qdq.onnx`（NPU） | 同上 | 27.98 MB |
| `arcana_matto_v2_1_fp32.onnx`（参考） | 同上 | 107.45 MB |
| `arcana_mago_v1_q8.onnx` | `01-模型权重/自研塔罗模型/魔术师-Mago-三语搜图文本塔/` | 36.23 MB |
| `arcana_mago_v1_top8k_tag_emb_int8.npz` | 同上 | 4.73 MB |
| `tokenizer.json`（4 万词表） | 同上 `词表与分词器/` | 2.71 MB |
| `arcana_mago_v1_vocab_map.json` | 同上 | 0.6 MB |
| `aux_nsfw_nudenet_640m_q8.onnx` | `01-模型权重/开源辅助模型/敏感内容识别-NudeNet/` | 24.9 MiB |
| PP-OCRv4 `det_infer / cls_infer / rec_infer` + `ppocr_keys_v1.txt` | `01-模型权重/开源辅助模型/文字识别/通用文字识别-PPOCRv4/` | 15.5 MiB |
| manga-ocr INT8 encoder/decoder | `01-模型权重/开源辅助模型/文字识别/漫画日文竖排识别-manga-ocr/` | 126.1 MiB |

**Matto v2.1 契约**（`02-项目文档/03-验收报告/Wave2 验收报告/matto21_q8.json`）：30.7 MB、481 算子、`conv_integer = 0` / `matmul_integer = 0` / `fp16_cast = 0` / `external_data = 0`；parity vs fp32：`logits_d` 0.99992（min 0.99976）、`logits_j` 0.99994（min 0.99985）、`aes` 1.0、`emb_sem` 0.99968（min 0.99876）、`emb_vis` 0.99954（min 0.9976）、`sp_64` 0.99934（min 0.99831）；**overall = PASS**。
**Mago v1 契约**（`arcana_mago_v1_io_contract.json`）：输入 `input_ids` / `attention_mask`（`int64 [B, T]`，`T ≤ 64`），输出 `emb_sem`（`float32 [B, 768]`，L2 归一化），tokenizer 40000 词，canary 198/200，opset 17，ORT ≥ 1.16。

### 3.3 必须先解决的「方案与现实冲突」

| # | 冲突 | 说明 |
|---|---|---|
| 1 | **Matto v2.1 的标签质量远低于现役 v1** | `matto21_biz_eval.json`：v2.1 best F1 **0.30362**（thr 0.75，precision 0.31326 / recall 0.29455，avg_n 30.83）；v1 同协议 baseline F1 **0.63386**（thr 0.35）。`项目总览.md:111` 也明写「Mondo v2 0.5204 ＞ Matto v2.1 0.3036 ＞ Matto v2 0.2201，均低于首版 v1 的 0.6339」⇒ **换模型会让打标准确率腰斩**。方案 1.1 表格只写「模型体积缩小 4.3 倍」，未提 F1 下降 |
| 2 | **Matto v2.1 的检索向量几乎不可用** | `matto21_biz_eval.json:190-193`：`emb_sem_R@10 = 0.00333`、`emb_vis_R@10 = 0.0`；v1 baseline 也只有 `0.01438` / `0.01012`。而 `wave2_final_summary.json:385` 注明「P2 emb/sp heads had never been trained (still kaiming-initialised)」⇒ **视觉查重/相似推荐会全面失效**（问题 6 的 DINOv2 兜底直接归零） |
| 3 | **中日文搜图显著偏弱** | `项目总览.md:112`：英文 R@10 **0.948**，中文 **0.236**，日文 **0.264**。方案 1.1 写「实现手机端本地中/日/英自然语言离线搜图」，实际中日文召回很低 |
| 4 | **输入分辨率 448 → 384** | 现役 `student_v3_2_2_q8.onnx` 输入 `448×448`（`AutoTagger.kt:1757`、`:2166`、`:2356-2377` 全部硬编码 448）；Matto v2.1 是 `384×384`。方案 3.1.1 要求改。**注意**：`wdConvNextInput`（`:2356`）的 448 白底居中 + BGR `[-1,1]` 归一化必须整体对齐新契约，不能只改数字 |
| 5 | **向量维度全变** | v1.2.9 写 `emb_sem` 768 / `emb_vis` 1024；Mago v1 输出 768。`AiFeatureCodec.kt:19,22` 的 `SIGLIP_DIM = 512` / `DINOV2_DIM = 384` 已经是错的，换模型后必须一次性统一，并写 `Migration(12, 13)` 清空旧向量（参考 `AppDatabase.kt:240-243` 的 v10→v11 做法） |
| 6 | **词表从 22000 变 22000 但内容不同** | `AutoTagger.kt:2567` `WD_TAG_COUNT = 22000`、`:2568` `JTP_TAG_COUNT = 8886`。Matto v2.1 的词表需按 `arcana_matto_tags_22k.txt` 重新对齐；`AppDatabase.kt:279-295` 的 `MIGRATION_11_12` 已经演示过「词表下标语义变更必须清空 `wdJtpSparse`」 |
| 7 | **OCR 链路重复** | 工程已引入 ML Kit Bundled OCR（`app/build.gradle.kts:58-59`），方案又要接 PP-OCRv4 ⇒ 需二选一 |
| 8 | **`WorkManager` 未引入** | 方案 4.2.2 要求「后台 WorkManager 增量重算」，但 `grep` 确认全工程**无 `androidx.work` 依赖** |
| 9 | **ArcanaSessionManager 未存在** | 方案 4.1 要求统一管理 5 个 ONNX 会话生命周期；现役是 `AutoTagger` 内的 `ManagedOrtSession` / `ManagedCloseable`（`:164-244`）+ 各处 `release*Session()` 散落调用 |
| 10 | **`ArcanaModelRegistry` 未存在** | 方案 2.2 要求单一真相源；现役模型名与 SHA-256 硬编码在 `AutoTagger.kt:2564-2604` |

### 3.4 对 V2 方案的建议修订

1. **Phase 0 的路径必须先修正**：`arcana_wave2_release` 不存在，应改为「从 `01-模型权重/` 直接取 ONNX 跑契约扫描」，并把生成的 `onnx_io_contract.json` 与现有 `app/src/main/assets/models/model_io_contract.json`（schema_version 2，记录的是 **v1.2.9 现役模型**，不含 Matto v2.1）合并。
2. **备份分支要建在 `C:\PicTagArchive`（根仓库）**，不是 `C:\PicTagWorkspace\PicTagAndroid`（无 git 且是旧副本）。
3. **把「换模型」与「修 bug」彻底分两批**：本提纲第 1、2 章的 10 个 bug 与 P0/P1 修复**不依赖任何模型更换**，可以先单独发一版；换 Matto v2.1 属于「准确率下降但体积减 4 倍」的取舍，需要用户明确拍板。
4. **补齐方案缺失的资产**：`aux_nsfw_marqo_384_q8.onnx` / `arcana_index_binary512_proj.onnx` / `arcana_index_idf_22k.npy` / `arcana_fortuna_v2_*` 都要先产出，否则方案 3.2 / 3.3 / 3.4 无法执行。
5. **方案 6 的验收指标要加「F1 不低于 v1 的 0.6339」这一条**，否则真机验收会只报体积和耗时、漏掉质量回归。

---

## 4. 建议实施顺序

> 原则：**先止血（崩溃/丢数据），再修功能，最后做模型升级**。每批可独立发版、独立验收。

### 第 1 批｜崩溃与数据安全止血（不依赖任何模型改动）
1. P0-1 release 正式签名
2. P0-4 `cropImage` 位图所有权
3. 问题 3/4：worker 未终止不得 close OrtSession；通知动作改 `getForegroundService`；`onTrimMemory` 用 in-flight 计数
4. 问题 2：`TaggingGates` 放行 `InterruptedException`；`ensureActive()`；取消标志改 session 对象；`stopNow()` 取消导入消费者
5. P0-2 诊断与打标互斥（`TaggingRuntime.mutex`）
6. P0-3 首次启动主线程阻塞
7. P1-6 `SimpleDateFormat` → `DateTimeFormatter`
8. P1-7 日志脱敏
9. 先 `git add -A && git commit` 建立基线（当前工作区源码未纳入版本管理）

### 第 2 批｜打标体验（问题 1 / 9 / 10）
1. 进度提到会话级（跨 8 张批）
2. `TaggingService.start()` 幂等 + 会话状态迁 `TaggingRuntime` + 全局通知节流 + 去 `setWhen`
3. UI / 通知只显示「N/M + 百分比 + 整批剩余时间」
4. ETA 会话级 + 慢图插值 + 首张初始值
5. 删除每张结束的「已完成第一阶段识别」播报

### 第 3 批｜查重与归档（问题 5 / 6 / 7）
1. 断开「相似 → 删除」链路（问题 6-①）
2. 新增 `pixelHash` 精确层 + `Migration(12, 13)`（问题 6-②）
3. 三个入口加「统一建文件夹」（问题 5）
4. pHash 阈值收紧 + 补传 `dinoCosine` + 修 bit 63（问题 6-③④⑤）
5. 归档：接通 `series_groups` 回放 + 缓存 key 降敏 + 徽标不重扫 + O(n²) 分桶（问题 7.1）
6. 归档：覆盖率判定 + 剔除已归档成员 + signature 去 kind + 接入 `bindSeriesGroup`（问题 7.2）
7. 归档：弱规则收紧 + 置信度 + UI 默认只出三类（问题 7.3）
8. 归档：写操作改 `suspend` + 结果驱动 + 失败提示 + 防重复点击（问题 7.4）

### 第 4 批｜性能与工程化
1. P1-1 `observeAlbums()` 拆 Relation
2. P1-2 / P1-3 / P1-4 全表与 O(n²) 治理
3. P1-5 导入进程级 + 孤儿文件清理
4. P1-10 `requestClose` 异步
5. P1-11 相册写入事务化
6. P1-13 `sourceUri` 索引 + v12→v13 迁移
7. 移除 `anime_head_yv11s_q8.onnx` + `camie_pruned_tags.json`（−10.55 MB）
8. 死代码清理（2.4 表）
9. P2-1 / P2-2 混淆与 lint

### 第 5 批｜V2 模型升级（需用户先拍板 F1 下降的取舍）
1. 补齐缺失资产（marqo nsfw / binary512 / idf / fortuna v2）
2. `ArcanaModelRegistry` + `ArcanaSessionManager`
3. Matto v2.1 接入（384×384 + 6 输出头）+ 向量维度统一 + `Migration(12, 13)` 清旧向量
4. Mago v1 三语搜图 + 端侧分词器（20 条测试句逐 token 比对）
5. PP-OCRv4 接入（与 ML Kit 二选一）
6. `indexed_model_version` + WorkManager 增量重索引
7. UI 全量中文化 + 「本地 AI 引擎」状态卡片

---

## 5. 测试缺口清单

现有 32 个单测（`app/src/test/java/com/pictag/app/`）集中在纯逻辑：`AppLoggerErrorRingTest` / `AppLoggerRotationTest` / `AutoTaggerLogicTest` / `B2BusinessRulesTest` / `B2ModelContractTest` / `B2P6BugFixRegressionTest` / `B2P7StabilityAndPrecisionTest` / `B2P8P0StabilityTest` / `CryptoManagerTest` / `DatabaseMigrationTest` / `DepthPipelineTest` / `GyroSpatialTest` / `MediaQueryBuilderTest` / `MediaRepositoryTest` / `P0ImportPipelineTest` / `P1ExperienceRulesTest` / `P3SpeedAndP0PolicyTest` / `P4MangaAndDiffTest` / `PerceptualHashTest` / `RoomMigrationV11Test` / `SeriesClusterDetectorV2Test` / `SeriesRenameCropTest` / `SeriesTagConsensusRefinerTest` / `SettingsPinTest` / `SettingsTaggingTest` / `TagCatalogAndPinyinTest` / `TaggingProgressTrackerTest` / `TaggingWatchdogClockTest` / `TranslatePipelineTest` / `V2ContractTest` / `VaultArchiveTest` / `ViewerLocatorTest`。

| 缺口 | 为何重要 | 建议用例 |
|---|---|---|
| **跨批进度累加** | 问题 1 的核心 | 8 张 × 3 批，断言 `fraction` 从 0 单调到 1，跨批不回零 |
| **取消后不再产生新 job** | 问题 2 的核心 | `stopNow()` 后 `queueGeneration` 递增；导入消费者被取消；`shouldIsolateFailure(InterruptedException()) == false` |
| **通知 snapshot 跨批不回退** | 问题 9 的核心 | 连续 3 批，断言 `highWaterPercent` 不回退、`lastSnapshot` 不被清空 |
| **`releaseAllSessions` 不发生在 in-flight 时** | 问题 3/4 的核心 | 模拟 worker 未终止，断言 `session.close()` 未被调用 |
| **差分图绝不出现在可删除列表** | 问题 6 的红线 | 构造「同构图换表情」图对，断言 `scanAllDuplicateGroups` / `findSimilarMedia` 结果为空 |
| **解码后像素哈希** | 问题 6-② | 同一图 JPG / WebP / 两次压缩 ⇒ `pixelHash` 相同；换表情 ⇒ 不同 |
| **pHash bit 63** | 问题 6-⑤ | 断言 `hash` 的 bit 63 可以为 1；`similarityPercent` 分母与实际位数一致 |
| **已归档不重复识别** | 问题 7.2 | 归档 10 组后再扫，候选数 = 0；跨夹组合（3+2+1）候选被过滤 |
| **范围只出三类** | 问题 7.3 | 「同画师三张独立插画」「长截图」「竖屏长海报」不进候选 |
| **归档按钮失败路径** | 问题 7.4 | `createdId == null` 时必须有错误提示；弹层关闭后操作仍完成 |
| `MIGRATION_11_12` | 唯一一条纯数据迁移（清空 `wdJtpSparse`），逻辑错了会把旧向量算到新标签上 | 两个迁移测试都补上并断言 `wdJtpSparse IS NULL` |
| `GalleryViewModel` 全类 | 乐观收藏序列号（`:1219-1243`）、导入队列（`:583-714`）、打标入口（`:753-794`）都是并发逻辑 | `TestScope` + `StandardTestDispatcher`：导入中 ViewModel 被 clear 后状态；连点收藏 5 次的最终值 |
| `TaggingRuntime`（214 行） | 进程级状态机：`stopNow` / `togglePause` / `queueGeneration` / `uncaughtHandler` | stopNow 后 generation 递增；pause 后 `repository.taggingPaused` 同步；uncaughtHandler 写 alert 且不改 running |
| `TaggingService` 生命周期 | `startForeground` 失败降级（`:44-80`）、`onTimeout`（`:95-103`）、WakeLock 配对 | Robolectric：模拟 `ForegroundServiceStartNotAllowedException` 后不崩且 `stopSelf` 被调用 |
| `MediaQueryBuilder` 注入边界 | 现仅测转义与结构，未测 `shuffleSeed` 越界/负数、1000+ 标签时 `IN (?,?,…)` 绑定变量超 999（`MediaRepository.kt:4924` 的 `SQL_ID_CHUNK = 500` 只保护 id 批量，**未保护 `excludedTags` / `selectedTags` 的 OR 分支**，`:197-201` 会生成 1000 个 `?`） | selectedTags 1000 个时 SQL 可执行性 |
| `cropImage` 位图所有权 | P0-4 的崩溃路径 | 整图裁剪 + 小图 + OVERWRITE 模式下断言 `fullImageCache` 中的位图 `!isRecycled` |
| `MediaRepository` 缓存一致性 | `evictThumbnails`（`:1080-1083`）硬编码 `intArrayOf(2,4,8)`，若 `thumbSampleSize`（`:1089-1095`）上限 8 改动会漏清 | 删除媒体后所有档位 key 均 miss |
| Compose UI 测试 | 全工程仅 1 个 `androidTest`（`ArcanaV322DeviceTest.kt`），无任何 `createComposeRule` | 至少给 `DiagnosticLogSheet`、`LockScreen`、`SeriesOrganizerSheet` 加语义测试 |
| `AppLogger` 并发写 | P1-6 的 `SimpleDateFormat` 竞态 | 16 线程并发 `AppLogger.i` 10000 次，断言无异常且时间戳格式合法 |
| `SeriesClusterDetector` 性能 | 问题 7.1 | 2000 张合成图，断言扫描耗时 < 阈值（防 O(n²) 回归） |

---

## 附录 A｜本轮审查覆盖的文件清单

**打标链路**（tagging-audit + 主线复核）
`TaggingService.kt`（453 行）、`data/TaggingRuntime.kt`（214）、`data/TaggingProgress.kt`（129）、`data/TaggingWatchdogClock.kt`（250）、`data/TaggingGates.kt`（128）、`data/TaggingOptions.kt`、`GalleryViewModel.kt`（1956）、`data/MediaRepository.kt`（4942，打标部分）、`ui/MechaComponents.kt`（1829）、`ui/ProgressOverlayHost.kt`、`MainActivity.kt`（354）、`PicTagApplication.kt`（124）、`data/AutoTagger.kt`（2827）、`data/ImportCoordinator.kt`（48）、`AndroidManifest.xml`（166）

**视觉查重 / 相似画面**（dedup-audit + 主线复核）
`data/PerceptualHash.kt`（173）、`data/AiFeatureCodec.kt`（459）、`data/SeriesClusterDetector.kt`（1012，P1Similarity 部分）、`ui/SimilarMediaSheet.kt`、`ui/ViewerScreen.kt`（相似对话框部分）、`ui/GallerySheets.kt`（`DuplicateCleanupDialog`）、`data/MediaRepository.kt`（`findSimilarMedia` / `scanAllDuplicateGroups` / `backfillPerceptualHashesIfNeeded`）

**套图差分归档**（主线复核）
`data/SeriesClusterDetector.kt`（全文）、`data/MangaContinuityAnalyzer.kt`、`data/MediaRepository.kt`（`scanSeriesClusters` / `verifyAndRefineClusters` / `refineMangaContinuity` / `createAlbumWithItems` / `createAlbumsBatch` / `addToAlbum` / `updateAlbumClusterMeta` / `refineAlbumClusterTags` / `persistSeriesGroups` / `loadSeriesGroups` / `bindSeriesGroup`）、`ui/SeriesOrganizerSheet.kt`（651）、`data/MediaEntity.kt`（325）、`data/AlbumDao.kt`（135）、`ui/PicTagApp.kt`（1757）、`data/SettingsRepository.kt`

**全量质量**（quality-audit）
`data/CryptoManager.kt`、`data/SettingsRepository.kt`、`data/AppDatabase.kt`（321，迁移 1→12 全链）、`data/MediaDao.kt`、`data/MediaQueryBuilder.kt`、`data/PinyinSearch.kt`、`data/ImageTranslator.kt`、`data/MarianTranslator.kt`、`data/DepthEstimator.kt`、`data/VaultArchiveManager.kt`、`data/SemanticModels.kt`、`AppLogger.kt`、`LauncherIconManager.kt`、`ui/GalleryScreen.kt`、`ui/CollectionsScreen.kt`、`ui/SettingsScreen.kt`、`ui/LockScreen.kt`、`ui/LocalMediaPickerScreen.kt`、`ui/VideoPlayer.kt`、`ui/DiagnosticLogSheet.kt`、`ui/theme/Theme.kt`、`app/build.gradle.kts`、`app/proguard-rules.pro`、`settings.gradle.kts`、`build.gradle.kts`、`app/src/main/assets/**`、`app/src/test/**`（32 个单测）

**文档与资产**
`D:\微信聊天记录\...\Pictag Android V2 Upgrade Plan (2).md`（196 行）、`C:\PicTagArchive\项目总览.md`（117）、`01-模型权重\模型清单.md`（58）、`02-项目文档\04-待做清单与决策记录\待做 端侧体验问题清单 27 条.txt`（28）、`02-项目文档\03-验收报告\Wave2 验收报告\*.json`（16 份）、`app/src/main/assets/models/model_io_contract.json`（349）、`app/src/main/assets/models/semantic_config.json`

## 附录 B｜术语与关键常量速查

| 名称 | 值 / 含义 | 位置 |
|---|---|---|
| `TAGGING_BATCH_SIZE` | 8（导入每 8 张起一次打标） | `ImportCoordinator.kt:29` |
| `PROGRESS_THROTTLE_MS` | 200 ms（导入进度节流） | `ImportCoordinator.kt:32` |
| `SCAN_REPORT_STEP` | 25（文件扫描计数步长） | `ImportCoordinator.kt:35` |
| `NOTIFICATION_ID` | 4102 | `TaggingService.kt:141` |
| `CHANNEL_ID` | `pictag_tagging_v4` | `TaggingService.kt:140` |
| `WAKE_LOCK_TIMEOUT_MS` | 2 小时 | `TaggingService.kt:139` |
| `POLL_INTERVAL_MS` | 400 ms（watchdog 轮询） | `TaggingWatchdogClock.kt:171` |
| `FREEZE_GAP_THRESHOLD_MS` | 10 s（冻结判定） | `TaggingWatchdogClock.kt:172` |
| `POST_THAW_GRACE_MS` | 15 s（解冻宽限） | `TaggingWatchdogClock.kt:173` |
| `DEFAULT_INACTIVITY_LIMIT_MS` | 120 s | `TaggingWatchdogClock.kt:174` |
| `DEFAULT_MAX_ITEM_LIMIT_MS` | 15 min | `TaggingWatchdogClock.kt:175` |
| `MAX_CONSECUTIVE_FAILURES` | 连续失败熔断上限 | `MediaRepository.kt`（`tagPendingInternal`） |
| `SQL_ID_CHUNK` | 500 | `MediaRepository.kt:4924` |
| `DEFAULT_SIMILAR_MAX_DISTANCE` | 8（pHash 汉明，**仅可用于推荐，不可用于删除**） | `PerceptualHash.kt:18` |
| `pHash` 规格 | 32×32 输入、8×8 低频、63 个 AC 系数、bit 63 恒 0（缺陷） | `PerceptualHash.kt:16-17, 99-102` |
| `blockHash` 规格 | 76 字节（2B textMask + 16B luma + 48B RGB + 8B dHash） | `AiFeatureCodec.kt:25` |
| `strictBlockExactMatch` 阈值 | luma ≤ 12 / RGB ≤ 14 / dHash ≤ 1 | `AiFeatureCodec.kt:353, 358, 362` |
| `WEBTOON_ASPECT_THRESHOLD` | 2.2（单图条漫高宽比） | `SeriesClusterDetector.kt:177` |
| `MUTUAL_KNN_K` | 6 | `SeriesClusterDetector.kt:174` |
| `WD_TAG_COUNT` | 22000 | `AutoTagger.kt:2567` |
| `JTP_TAG_COUNT` | 8886 | `AutoTagger.kt:2568` |
| `CAMIE_SIZE` | 512 | `AutoTagger.kt:2592` |
| 主模型输入 | `448×448`、BGR `[-1,1]`、白底居中 | `AutoTagger.kt:1757, 2166, 2356-2377` |
| 向量维度（实际） | `emb_sem` 768 / `emb_vis` 1024 | `AutoTagger.kt:2151-2179` |
| 向量维度（常量，已腐化） | `SIGLIP_DIM = 512` / `DINOV2_DIM = 384` | `AiFeatureCodec.kt:19, 22` |
| 文本塔 | `semantic_text_q8.onnx`，输入 `int64 [1,52]`，输出 `text_embeds [1,512]` | `model_io_contract.json:154-192`、`SemanticModels.kt:323` |
| Room 版本 | 12（`pictag.db`，SQLCipher 4.6.1） | `AppDatabase.kt:24, 302` |
| 当前 APK | `PicTag-1.2.9-ArcanaMattoV1-release.apk` 501.11 MB | `06-安装包/` |

---

## 结尾：本轮未做的事

- **未修改任何工程文件**（无 write / edit / 删除 / 移动）。
- 未运行 `gradlew assembleDebug` / 任何测试 / 任何 ADB 命令。
- 未联网搜索。
- 未能验证的怀疑（已在正文标注「不确定」）：`MediaRepository.kt:2775` 与 `:3724` 的 `migrationMutex.withLock` 是否存在嵌套调用（`Mutex` 不可重入，若嵌套即死锁）。
