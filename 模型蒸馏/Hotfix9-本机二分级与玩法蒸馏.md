# ArcanaTag hotfix.9 本机二分级与行为蒸馏

适用 RTX 4060 Laptop、32 GB 内存。只做全年龄 / R18 和行为多标签，不重训检索、角色或画风。以下数字是采集及验收目标，当前没有人工标注训练库或新权重。APK 仍使用原有模型，专项头通过验收并随后续版本打包才会启用。

## 1. 先解决分级

**第一轮只准备 1,500 张人工判定的独立样本。** 先取 500 张全年龄、500 张 R18、500 张历史错判与边界样本。边界图也要归入两类之一，无法确认的先不入训练。每组按同一标注规则处理，显式性行为或明确性化的私密部位展示归 R18，服装、亲吻、拥抱、束缚、文字或单个词根不能单独决定分级。由图库主人先审同一批 100 张边界图，固定画风、遮挡、非性化裸体等争议口径。只使用有权使用且符合成年内容要求的素材。

1. 第一轮先分为 900 张拟合、300 张选阈值、300 张留作小规模盲测，尽量按来源和画风分层。先用原始 Marqo 输出，正类是第 0 列，计算 `z = logit[0] - logit[1]`。对比原值 0.50 和拟合 `sigmoid(a*z + b)`。校准可改变工作阈值，无法修正错误排序。若漏判集中于特定画风，才加冻结特征头。
2. 正式阶段目标 6,000–10,000 张，包含首轮数据。封存集保留真实图库比例，另建高难度集。按作品、作者或来源关联、近重复和视频分组固定 train/dev/calib/test 约 70/10/10/10。已看过结果的首轮盲测不能再当正式封存集。先去重再分组，同页裁切、套图、差分、相邻帧不可跨组。
3. 分级学生的输入是单张图的两段分别 L2 归一化的向量 `emb_sem[768]` 和 `emb_vis[1024]`，可再加 Marqo 的 `logit(clip(p,1e-5,1-1e-5))`。输出一个 logit。分别比较仅校准、只用向量、向量加 Marqo。只用向量时将 `marqoWeight` 置 0。纯校准可令 1792 个向量权重为零。当前 Android 仍调用 Marqo 以保留回退路径。
4. 首轮建议不使用教师软标，只拟合人工真值。扩大数据后，教师只给未标注的训练图片提供辅助监督。有人工值时用 BCEWithLogits，缺少人工值且教师在开发集有足够精度时才加软目标，损失起点 `L = L_human + 0.2 * L_soft`，两项按各自有效数取均值。学生输入也用 Marqo 时，不在同张图片上让学生照抄自己的输入。用纯人工标签训练该分支。未标注、教师无输出、被屏蔽的列全部用 mask，禁止填 0。
5. 在校准集上选择满足精确率目标的最高召回工作点。若实际阈值为 t，把偏置调整为 `b - log(t/(1-t))`，端上固定 `threshold=0.5`。校准变换如有缩放，同步合入全部权重与偏置。报告 PR-AUC、精确率、召回率、全年龄误报率、R18 漏判率和混淆矩阵。起点为精确率 ≥95%、召回率 ≥90%，同时对比旧版同集实际分数。达不到先保留旧策略。测试分区不参与选参。
6. 图片先验收，再单列 GIF / 视频。以整部作品为单位评价，人工核对关键帧覆盖、孤立峰值及相邻帧。防止 100 帧视频的极大值直接套用单图阈值。软件只有全年龄和 R18 两类。人工锁定优先，失败或不确定的复核标志只用于提醒。补索引、文件名和玩法预测均不能改分级。

## 2. 教师、学生与许可证

| 用途 | 具体选择 | 使用限制 |
| --- | --- | --- |
| 二分类教师 | [Marqo/nsfw-image-detection-384](https://huggingface.co/Marqo/nsfw-image-detection-384)，模型卡标注 Apache-2.0 | 首选已有本地量化图对齐端上行为。先做人审校准，教师不作真值。 |
| 通用行为教师 | [SmilingWolf/wd-convnext-tagger-v3](https://huggingface.co/SmilingWolf/wd-convnext-tagger-v3)，模型卡标注 Apache-2.0 | 只取真实存在、含义一致的输出列。 |
| 补充行为教师 | [RedRocket/Hydra](https://huggingface.co/RedRocket/Hydra)，模型卡标注 Apache-2.0 | 仅在对应领域有开发集增益时启用。必须使用该权重版本配套的标签映射，不能沿用旧 JTP 的下标。 |
| 学生 | 新训练的 1 个二分类线性头、16–24 个独立 sigmoid 行为输出，建议由权利人按 Apache-2.0 发布 | 复用冻结 Arcana-Matto v1 448。高、中共用，Lite 384 需独立训练和验收。 |

项目的 [Matto 模型卡](models/Arcana-Matto.md) 标注 Apache-2.0。上游页面上的许可证、项目本地的声明和具体导出文件的来源是三份不同证据。历史脚本可能包含其他教师。**严格执行许可约束时，先锁定每个教师、冻结编码器、学生和转换版本的仓库、提交、权重哈希、LICENSE、NOTICE 和转换记录。** 只接受 MIT / Apache-2.0。缺失、许可不明或混入其他权重时暂停使用该权重，尤其不能仅凭仓库代码许可证给权重重新授权。若 Matto 训练来源无法确认，先交付人工标注与 Marqo 校准实验，暂停依赖其向量的学生导出。任何样本、标签库和分发许可另行核验。

本机从 Android 源资产逐文件计算的 SHA-256 如下。与上游原始权重哈希分开保存。

| 文件 | SHA-256 |
| --- | --- |
| Arcana-Matto-v1-448-Q8.onnx | `478a2c0d0c746bdce18a40c17795dff8d46acc54b1e37fad96c28170236289c8` |
| Arcana-Matto-Lite-v2.1-384-Q8.onnx | `b7cd8b1965bf49bebed2cd5fb7cd18897d09e81f35fec33afb373c51fa817838` |
| marqo_nsfw_384_q8.onnx | `916f610fd7f706f85669f020a2e2e2f22b1b14c86b23c544dadeb14be26ad850` |

## 3. 首批行为如何筛选

[候选表](../应用工程/PicTagAndroid/app/src/main/assets/action_concepts.json) 包含 24 个 ID，父子关系用于定向检索和寻找难负例。搜“乳头”可召回“玩乳头”及其细分，单纯出现母词不能推断子代。“乳头”也不是必需的硬门控，遮挡时可能漏检。不把文件名、词典别名、同作品其他页当作训练真值。行为之间允许共存，不能做 24 选 1。

| 家族 | 候选 ID | 难负例举例 |
| --- | --- | --- |
| 部位与动作 | nipple_play、nipple_tweak、nipple_pull、licking_nipple | 只显示部位、相邻部位接触、动作类型不同 |
| 束缚与道具 | bondage、shibari、breast_bondage、ribbon_bondage、gagged、leash_pull | 绳索装饰、服装蝴蝶结、仅有道具 |
| 其他行为 | petplay、exhibitionism、spanking、tickling、foot_tickling、tickling_armpits | 普通动物耳、户外背景、相近手势 |
| 亲密互动 | kiss、french_kiss、kissing_neck、kissing_cheek、hug、mutual_hug、hug_from_behind、holding_hands | 面部靠近、拥抱物品、并排站立、手部重叠 |

当前 APK 的 WD 清单有 590 个显式屏蔽列，包含 `explicit`。按完整规则组核对 24 个候选，3 个有可用 WD 规则，13 个有直接 JTP 规则，两者交集 1 个，另 9 个没有直接可用规则。这里统计输出列覆盖，不能替代准确率和样本频次。`nipple_play` 仍有 JTP 路径，三个子代缺直接规则。应重新运行通过许可核验的教师，单独保存软分数和有效位，禁止直接复用历史训练流水线中已清零的列或全局解除屏蔽。

先做 4 个高优先概念的小规模可行性实验，每类约 80–100 组正例和同量易混负例。正式目标先选 16 个，数据允许再到 24 个。建议备选池 8,000–15,000 张定向去重图，尽量与分级样本复用，可多标签。**每个概念同时满足下表才入选。** 若真实命中率仅 1%，随机抽样为得到 250 个正例平均就要约 25,000 张，所以要用母词、教师分歧和旧版错例定向找图。

| 每个概念 | 训练 | 开发 | 校准 | 封存测试 | 合计 |
| --- | ---: | ---: | ---: | ---: | ---: |
| 不同作品组正例 | 150 | 20 | 30 | 50 | 250 |
| 已确认的难负例组 | 150 | 20 | 30 | 50 | 250 |

每个概念先按作品组去重，同组正负冲突按正例计一次。50 个测试正例只适合筛查，关键概念应继续扩至 100–200 个。每类调整独立阈值，初始目标精确率 ≥85% 且召回率 ≥75%，逐类报告 AP 和与旧版差值。若教师未知或开发集错误率高，按人审标签训练该列。不到 16 类时暂不上行为包，分级可先单独上线。

## 4. 本机执行顺序

### 第一步　整理清单和统计覆盖率

在仓库根目录使用 [hotfix9_samples.py](scripts/hotfix9_samples.py)。只读 UTF-8 JSONL，统计不依赖 GPU 或第三方包。每行一个样本，id 建议取文件内容哈希，group 用作品或近重复簇 ID。只有确认过的标签才写入 positive 和 hard_negative，其余均未知。下面是格式示意。

```json
{"id":"img001","group":"work001","split":"train","r18":0,"positive":["hug"],"hard_negative":["kiss"]}
{"id":"img002","group":"work002","split":"calib","r18":1,"positive":["nipple_play"],"hard_negative":["nipple_pull"]}
{"id":"img003","group":"work003","split":"test","r18":null,"positive":[],"hard_negative":["shibari"]}
```

```powershell
$python = ".\应用工程\PicTagDemo\.venv\Scripts\python.exe"
& $python -B ".\模型蒸馏\scripts\hotfix9_samples.py" --self-test
& $python -B ".\模型蒸馏\scripts\hotfix9_samples.py"
& $python -B ".\模型蒸馏\scripts\hotfix9_samples.py" ".\reviewed.jsonl"
```

无参数显示本版已启用的直接规则。传入人工清单会报告分区统计和按训练正例组数排序的 `first_batch`。这只是最低数量筛选，需另检样本来源偏差、标注质量和模型效果。脚本不做图像去重、训练或自动授权。

### 第二步　顺序提取教师分数和学生特征

- 按 8 GB 显存做保守预算，先检查本机可用值。一次只跑一个模型，GPU 批量从 4 起，显存紧张降到 2 或 1。FP16 仅用于支持的教师，Matto 的 Q8 图优先走现有可工作的 ONNX Runtime CPU 路径。内存 32 GB 时两个读图线程即可起步，缓存每 256 张落盘，按图片 ID 断点续跑。无需同时载入三个教师。
- 固定 32 张授权样本做预处理对照。Matto 448 做 EXIF 旋转、透明白底、等比居中、BGR、除以 127.5 再减 1。Marqo 采用本版 RGB 拉伸到 384、归一化到 [-1,1]、NCHW。对照 [Android 推理](../应用工程/PicTagAndroid/app/src/main/java/com/pictag/app/data/AutoTagger.kt) 与 [PC 推理](../应用工程/PicTagPC/arcana_engine.py)。其他教师按各自模型卡处理。比较输入张量和列名，不能因为尺寸一致就认为预处理相同。
- 每张保存 `id, group, split, encoderSha256, emb_sem, emb_vis, marqo_p, teacher_p, teacher_mask, human_y, human_mask`。两个向量共 1792 维，FP16 每 1 万张约 34.2 MiB，另算标签、文件和索引。第一阶段完全不需要缓存整张图的中间特征图。
- 先单跑 Marqo。行为阶段再单跑 WD，领域缺口再用 Hydra。分别校准，对一列没有可信教师的样本，将对应 `teacher_mask` 置零。教师分歧送人审。确认有同义关系的输出可取最大值，但部位出现、母词或单个道具均不能自动产生行为正例。

### 第三步　拟合、校准和导出

1. 在 FP32 上训练两个独立的线性层 `Linear(1793,1)` 和 `Linear(1792,K)`。从 AdamW、学习率 0.001、weight decay 0.01、batch 128、最多 30 轮、连续 4 轮开发集无提升早停开始。缓存完成后可以直接用 CPU。试验记录随机种子、输入哈希、每列支持数、误报和漏报。
2. 行为做带有效位的多标签 BCE。正负失衡时先按概念采样，加权上限可从 4 起。先拟合人工基线，再同分区加入软标。只接受盲测中能改善目标误差的版本。不要只看平均分，尤其要检查母词单独出现、近义动作和不同画风。
3. [专项头读取器](../应用工程/PicTagAndroid/app/src/main/java/com/pictag/app/data/tagging/SpecialistHeads.kt) 的 APK 资产位置为 `app/src/main/assets/models/specialist_v1.json`。输出格式为下表。当前一次只装配一个编码器的头。分级和行为可单独发布。缺包、模型哈希不符、向量非有限或结构异常回退原路径。端侧校验元数据不能替代许可证核验。
4. 训练仅改变线性层。先导出 FP32 JSON，使用同一份向量对比 Python 和 Android，建议概率绝对差 ≤0.0001 且二分判定和各 ID 完全一致。再端到端复验 32 张图和 10 段视频，检查分级、补索引前后、人工锁定、播放时间点和大库吞吐。建议打标速度回退不超过 5%。以上均为待验收标准。

| 字段 | 约束 |
| --- | --- |
| version、license、encoderSha256 | 1、MIT 或 Apache-2.0、与实际 Matto 完全相同的 64 位小写十六进制 SHA-256 |
| sources | 非空数组，每项有 id、license、sha256。含实际使用的教师和编码器，各自另存来源凭据。 |
| rating | 可选对象，包含 weights 数组 1792 项、bias、marqoWeight、threshold 固定 0.5 |
| actions | 可选对象，键为 16–32 个允许的概念 ID，本轮最多 24 个。各值包含 weights 数组 1792 项、bias、threshold 0.10–0.95。阈值按概念单独校准，用户自定义阈值优先。 |

**建议的首个交付物**是 1,500 张分级试验的错判对照表，以及 24 个候选的有效样本数。先确认分级校准是否足够，再决定要不要跑行为教师和补哪些图。
