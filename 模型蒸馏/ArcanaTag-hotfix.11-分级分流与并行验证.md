# ArcanaTag 分级分流、蒸馏与并行验证建议

## 现状和目标

当前 Android 基线为 1.0.0-hotfix.11。用户只要“全年龄 / R18”两个结果。教师、学生和随包新增权重只接受 MIT 或 Apache-2.0。以权重发布页、底座、训练来源和各自许可为准。没有许可证据的候选先排除，也不要用于生成伪标签。标记为 OpenRAIL 的模型不参与这条训练路线。原始文件与人审数据保留在本机。

[imgutils 的 NSFW 源码](https://dghs-imgutils.deepghs.org/main/_modules/imgutils/validate/nsfw.html) 中 nsfwjs 和 inception_v3 可供选择。[插画评级](https://dghs-imgutils.deepghs.org/main/_modules/imgutils/validate/rating.html) 和 [局部检测](https://dghs-imgutils.deepghs.org/main/_modules/imgutils/detect/censor.html) 另有入口。未核实提到的特定七模型清单，请勿推定某七个模型或前三个许可。不同功能的模型可分别路由。

## 推荐的最小工作流

| 任务 | 端侧现状或候选 | 约束 |
|---|---|---|
| 作品类型 | 当前复用 Matto 的写实、无人、漫画等现有信号。另可评估 [DeepGHS anime_classification](https://huggingface.co/deepghs/anime_classification) 的 mobilenetv3_v1.5_dist，模型卡标 MIT | 覆盖插画、动画、漫画、3D、非绘画。非绘画也可能是文档、截图或图案。跳过 [anime_real_cls](https://huggingface.co/deepghs/anime_real_cls) 的 OpenRAIL 权重 |
| 通用分级 | [Safety S](https://huggingface.co/OwenElliott/image-safety-classifier-s) 已内置。可在 PC 评估 [Safety L](https://huggingface.co/OwenElliott/image-safety-classifier-l) | 模型卡标 MIT。NSFW 包含强暗示，不能直接当个人 R18 标准 |
| 插画分级 | [DeepGHS anime_rating](https://huggingface.co/deepghs/anime_rating) 的 mobilenetv3_sce_dist 已内置。PC 可另测 [WD EVA02 Large V3](https://huggingface.co/SmilingWolf/wd-eva02-large-tagger-v3) | 前者模型卡标 MIT，后者标 Apache-2.0。R15 或 questionable 先交人审确定边界。不能把“含某个标签”直接当作 R18 |
| 有争议的局部 | 先用原图分块复核。[DeepGHS anime_censor_detection](https://huggingface.co/deepghs/anime_censor_detection) 可以列入调研 | 仓库标 MIT，官方实现提到 YOLOv8。待具体权重及底座许可核清前不作为教师或随包组件。局部命中只形成辅助证据 |

hotfix.11 已做的部分为通用分级、基于主模型信号的条件复核、长图分段和视频相邻帧确认。未加额外画风模型或局部检测器。通用分数小于 0.15 时跳过复核。符合路由时通用和插画 R18 分别占 0.45 和 0.55。这是初始决策规则，不能当作经过校准的真实概率。纯色和几何测试中两张几何图的插画 R18 分数为 0.913 和 0.988，而 Safety S 仅为 0.049 和 0.044。已加入阻止单路翻转的回归测试。下一轮应专门寻找这种保护造成的漏判。

## 向一个模型收敛

1. 先准备 1,500 张独立图，全年龄、明确 R18、历史错判或边界各 500。只使用有权使用的合规素材，成人内容限明确成年。按真人、Cosplay、插画、漫画、3D、截图、纯文字或几何图分层。相邻帧和同套作品按组划分，900 拟合、300 调参、300 封存盲测。边界样本需最终人工定为 0 或 1。交叉验证渠道时单独记录视频整段错误。
2. 用相同盲测集比较 Safety S、当前条件复核、独立画风路由和一个共享主干分类头。分别报误报率、漏报率、每类样本数、精确率和召回率，保留原始评分，避免用总体准确率掩盖边界错误。少数类样本不足时补样，禁止训练集和测试集出现同一套图。
3. 若路由收益明确，再扩充到 6,000～10,000 张，分批运行获准的 PC 教师，存各路概率和冲突，先用人工答案校准每一路。基于已经存在的 Matto 768 维语义和 1024 维视觉特征训练独立二分类头。学生以人审标签为主、教师软目标为辅。若目标为真正单次前向推理，训练时不拼接外部模型的输出，导出时将新头接入 Matto 同一张图，并让运行时跳过外部模型。Lite 单独训练和验收。仅打包成一个 ONNX 文件不会减少多套主干的计算。端侧复用已有特征的可行性需先通过线性分类试验验证，若区分能力不足再针对错例微调末层。
4. 旧版交接手册中的 safetyWeight 属于额外输入。把它设为零仍需在运行时检查是否真正跳过 Safety S 和 Anime Rating。必须回归原标签、人工锁定、补索引、长图与视频。独立保存版本和回滚路径，达到验收要求再发布。

## 并行实测和启用条件

本机为 Intel Core i9-14900HX，ONNX Runtime 1.22.0 CPU。Matto v1 448 与 Safety S 224 使用 6 张工程测试 PNG，预热后交替次序跑 4 轮，每种 24 个样本。计时只包括两次模型调用和等待，不含解码、可选的插画复核、数据库、手机硬件加速或长时间温控。相同线程配置下顺序与并行输出在数值容差内一致。

| 配置 | 每张耗时中位数 | P95 |
|---|---:|---:|
| 先后执行，各 4 线程 | 185.18 ms | 204.05 ms |
| 同时执行，各 4 线程 | 175.95 ms | 185.42 ms |
| 先后执行，3 与 1 线程 | 241.69 ms | 249.43 ms |
| 同时执行，3 与 1 线程 | 222.70 ms | 238.84 ms |

各 4 线程并行相对顺序约快 5%，但同时占用的线程可能翻倍。3+1 并行较同配置顺序快约 8%，仍慢于两模型顺序各用 4 线程。不能外推到手机。[ONNX Runtime 线程文档](https://onnxruntime.ai/docs/performance/tune-performance/threading.html) 说明多个会话可能争抢计算资源。

手机优先试主模型在可用的硬件加速器上运行，通用分级在 CPU 并行，等两者完成才决定是否启动插画复核。两个模型共享只读的已解码图，避免并发修改或提前回收 Bitmap。每个任务限一对并发会话，若已有多图并发，先限制任务数。用同批文件比较顺序、同图并行和跨图流水线，至少测试 10 分钟的前台和后台稳态吞吐、峰值内存、发热、耗电、取消、暂停与恢复。收益不足则继续顺序运行。
