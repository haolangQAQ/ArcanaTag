# 图库打标 Demo（PC 端）

当前范围：扫描 `C:\图片\视频` 和 `C:\图片\新建文件夹`，两边共 **7,067 个媒体文件**，已全部完成扫描和打标。

## 启动

双击桌面快捷方式“图库打标 Demo”，会直接打开原生窗口（WebView2），**不会弹出命令行窗口**。

- 如果窗口没有出现，先看任务栏；再次双击会提示“已经在运行”。
- 需要查看启动日志时，运行 `start_demo.bat`（会打开命令行窗口，仅用于排查）。
- 服务地址仍是 http://127.0.0.1:8765，日常不需要手动打开浏览器。

## 使用

- 首次点“扫描并打标”：确定 = 全量 1,044 个文件；取消 = 先跑 20 个试用。
- 左侧标签筛选：多选是 AND 关系。
- 顶部可按 R18 / 非 R18 过滤，搜索文件名或标签。
- 视频卡片左上角有“▶ 视频”，点开可在窗口内直接播放。
- 详情页可添加/删除标签、手动切换 R18 标记。

## 打标方式

- 图片：WD14 ViT v3 Q8（448px）+ NudeNet 320n。
- 视频：ffmpeg 均匀抽 12 帧（最大边 640），逐帧 WD14；NudeNet 每 3 帧跑一次。
- 视频标签取各帧最大置信度；任意一帧判为 R18，整段视频即 R18。
- R18 判定：WD14 `explicit` ≥ 0.5，或 NudeNet 显式裸露 ≥ 0.5。
- GPU：`onnxruntime-directml`，优先 `DmlExecutionProvider`；不可用时自动回退 CPU。
- 实测：RTX 4060 Laptop 上约 **1–2 秒/视频**，全量约 30–40 分钟。

## 55 个标签

用户选定的 46 个 + 新增 9 个：

- 玩乳头：`nipple_stimulation` / `nipple_tweak` / `nipple_pull` / `licking_nipple`
- 乳夹：`nipple_clamps`
- 挠痒：`tickling`
- 挠脚心：`tickling` + `feet` / `soles` / `foot_focus`
- 足球服：`soccer_uniform` + 文件名关键词「足球 / soccer」
- 棒球服：`baseball_uniform` + 文件名关键词「棒球 / baseball」
- drone头：`drone` / `hood` + `mask` + `latex`，以及文件名关键词「drone / 乳胶头套 / gimp」
- 高弹运动裤：`leggings` / `yoga_pants` / `sportswear` + `pants`；白丝标签会排除高弹运动裤
- BDSM：WD14 `bdsm`，并从束缚、绳缚、口塞、眼罩、手铐等强 BDSM 子标签自动派生

调教、时间停止、俘虏、潮吹、主奴目前缺少稳定的 WD14 标签，主要靠手动。

## 与手机同步

Android App 的“设置 → 同步”里点“启动 Wi-Fi 同步”，会显示：

- 手机地址，例如 `http://192.168.1.5:8766`
- 一次性配对码

电脑双击桌面上的 **`PicTag手机标签同步.bat`**，粘贴地址和配对码，即可双向同步标签。也可以直接用命令行：

```bat
sync_phone.bat --host http://192.168.1.5:8766 --token 配对码 sync-tags
sync_phone.bat --host http://192.168.1.5:8766 --token 配对码 sync-tags --full
sync_phone.bat --host http://192.168.1.5:8766 --token 配对码 pull 文件哈希 --out "C:\图片\从手机同步"
sync_phone.bat --host http://192.168.1.5:8766 --token 配对码 push "C:\图片\视频\a.mp4"
```

- 标签按“文件名 + 大小”匹配，再用 SHA-256 确认；找不到时加 `--full` 全库哈希。
- 标签冲突：双方都有修改时间时取较新的一方；没有时间信息时取并集，避免首次同步互相覆盖。
- 手机和电脑必须在同一 Wi-Fi；不经过互联网。同步期间手机保持屏幕常亮。
- 手机媒体是加密存储的，`pull` 会解密后保存到电脑；`push` 会加密后存进手机。

## 数据

- 数据库：`data/demo.db`
- 缩略图：`data/thumbs/`
- 模型：`models/wd14/model.onnx`（约 99 MB）、`models/nudenet_320n.onnx`（约 12 MB）

## 已知限制

- 视频只做视觉抽帧，不做音频分析。
- 抽帧可能漏掉很短的特写；可调 `app/config.py` 里的 `VIDEO_SAMPLE_FRAMES`。
- 自动标签准确率有限，低置信度结果建议人工复核。
- 当前索引 `C:\图片\视频` 和 `C:\图片\新建文件夹`。
- 全程本地运行，不上传任何图片或视频；手机同步只在同一局域网内进行。
