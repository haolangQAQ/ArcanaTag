# ArcanaTag hotfix.10 本机蒸馏与验收手册

交接基线为 Android 1.0.0-hotfix.10，versionCode 156。目标设备为 RTX 4060 Laptop 8 GB 显存、32 GB 内存的 Windows 笔记本。最终只交付完整离线 APK。先验证全年龄 / R18，再试四个行为概念，样本充足后扩到 16～24 个。不要重训角色、翻译和语义搜索。

## 1. 接手时先核对现状

- 工程目录为仓库根目录（下文以 `<项目根目录>` 表示）。以当前工作树为准，保留用户现有修改。旧的《故障修复与三类标签蒸馏训练手册》只能作为历史参考。
- 下面路径中的 `assets` 指 `应用工程/PicTagAndroid/app/src/main/assets`，`data` 指 `应用工程/PicTagAndroid/app/src/main/java/com/pictag/app/data`。
- 现版已用 Safety S 分级，图片、视频和 GIF 有独立决策。没有新训练的行为头。检查 `assets/models/specialist_v1.json` 是否被后续工作新增。
- `模型蒸馏/scripts/hotfix9_samples.py` 是样本清单检查器。它不会训练模型。旧 `phase2_*.py`、PC 的 `tools/rating_probe.py` 和历史 Marqo 字段不能直接用于此版本。
- 先读 `data/AutoTagger.kt`、`data/rating/BinaryRating.kt`、`data/tagging/SpecialistHeads.kt`、`assets/action_concepts.json` 和 `assets/taxonomy.json`。标签的 ID 是主键，显示名会更新。
- 所有数据留在本机。只使用有权使用的素材，成人题材限明确成年且来源合规的内容。把原图、脸部、真实路径、文件名、图库备份和缓存放在 Git 工程之外。未经所有者确认不要外发。训练完成后 APK 只放通过验收的权重、标签和许可。
- 存放训练数据的盘建议预留 30 GB 以上可用空间，原图另计。先验证 100 张，再进行全量推理。

### 已核对的本地权重 SHA-256

| 文件 | SHA-256 |
|---|---|
| image-safety-classifier-s.onnx | `fef443ed68ae25ed693b6fef9e456071692ed3963cff4168acb39c3de6f017e7` |
| Arcana-Matto-v1-448-Q8.onnx | `478a2c0d0c746bdce18a40c17795dff8d46acc54b1e37fad96c28170236289c8` |
| Arcana-Matto-Lite-v2.1-384-Q8.onnx | `b7cd8b1965bf49bebed2cd5fb7cd18897d09e81f35fec33afb373c51fa817838` |

### 教师与学生必须满足的许可条件

只接受 MIT 或 Apache-2.0。记录模型仓库、精确提交、原始文件 SHA-256、转换后 SHA-256、LICENSE、NOTICE、标签表、转换脚本版本和训练来源。对具体权重和底座分别检查。仓库代码许可不能替代权重许可。证据不足的模型不参加训练和发布。

| 角色 | 选择 | 使用方式 |
|---|---|---|
| 现版分级和基准 | [OwenElliott Safety S](https://huggingface.co/OwenElliott/image-safety-classifier-s/tree/68667681a0a99593d9d1abcc70d83b6a400e6406) | 微调权重 MIT，SwiftFormer 底座 Apache-2.0。随包保存两份许可 |
| 可选分级教师 | [OwenElliott Safety L](https://huggingface.co/OwenElliott/image-safety-classifier-l) 和 [Freepik](https://huggingface.co/Freepik/nsfw_image_detector) | 模型卡标 MIT。先核对具体版本。Freepik 的四类输出需要先在人审集校准，不能将所有非正常类并成 R18 |
| 行为主教师 | [WD EVA02 Large Tagger V3](https://huggingface.co/SmilingWolf/wd-eva02-large-tagger-v3) | Apache-2.0。用该版本的 selected_tags.csv |
| 行为辅助教师 | [WD ConvNeXt Tagger V3](https://huggingface.co/SmilingWolf/wd-convnext-tagger-v3) | Apache-2.0。按标签名对应，每个教师单独做校准 |
| 可选兽人教师 | [RedRocket Hydra](https://huggingface.co/RedRocket/Hydra) | 仓库标 Apache-2.0。仅在领域验证集有增益且配套标签表确认时启用 |
| 学生 | 冻结本机 Arcana-Matto v1 448 加独立线性头 | 项目卡标 Apache-2.0。先核对历史教师来源，新增权重由权利人按 Apache-2.0 发布。Lite 使用独立权重和验收 |

如果 Matto 历史来源无法核清，仍可进行 Safety S 校准、数据整理与已核权教师的评估，暂停该学生的训练和发布。教师只在 PC 使用。对没有教师输出的标签，使用人工样本，禁止将缺失列设成零。

## 2. 图库主人准备什么

首轮 1,500 张独立图片即可。建议建立三个文件夹，全年龄 500、R18 500、历史错判与边界图 500。边界图也要最终给出 0 或 1，暂时拿不准的标为空值。优先让图库主人核定 100 张边界图的判定标准。分级只有全年龄与 R18，内部待复核标记不增加第三个等级。

整轮建议准备 12,000～15,000 张去重素材，包含前述样本并允许一图多标签。分级可扩至 6,000～10,000 张。四个行为试验先定向收集每类 80～100 组正例和相同数量的易混负例。正式阶段每类 250 组正例和 250 组难负例。命中率为 1% 时随机找 250 个正例平均需要 25,000 张，先用教师和旧标签筛候选再复核。

先按文件哈希去重，再按近重复、同一作品、同套差分、视频来源、相邻帧和同一页的切图分组。相同组绝对不能跨分区。对真人、Cosplay、漫画、插画、兽人和不同画幅分别统计。按组分层，第一轮 900 张拟合、300 张选阈值、300 张盲测。后续正式数据另留独立封存集，报告自然图库比例和困难集两种成绩。已看过的盲测图片不可重复当作封存测试。

### 行为第一批

| 父概念 | 子概念 ID | 中文名 | 易混负例 |
|---|---|---|---|
| nipple_play | nipple_tweak | 捏乳头 | 仅部位可见、手靠近但没有该动作 |
| nipple_play | nipple_pull | 拉扯乳头 | 其他互动动作或局部遮挡 |
| nipple_play | licking_nipple | 舔乳头 | 面部靠近、接触位置不同 |
| bondage | breast_bondage | 胸部绳缚 | 衣物装饰、单纯绳索、其他位置的束缚 |

这四个 ID 在本次核对的两份 WD 原始教师词表中有直接列。手机的 WD 学生输出存在屏蔽列，包含 explicit。不要全局取消屏蔽，也不要把手机的零值当作教师真值。两个 WD 教师的 nipple_stimulation 与应用父类 nipple_play 是需要人工验证的映射。用父词寻找难负例，不能用父词命中来认定某个子类。动作预测不改分级。

正式候选以 `action_concepts.json` 中的 24 项为准，按训练组覆盖、人工复核错误率、教师精确率和开发集增益排序。每类 150/20/30/50 组正例分别放入 train/dev/calib/test，负例同量。先做四类离线实验，手机当前读取器只接受 16～32 个有效行为输出。只有四类达标时保留离线报告，不填充假标签。若要发布四类，需要同步变更协议和回归测试。

### 训练清单

使用 UTF-8 JSONL。样本路径另放本地的 id 到文件映射。正例和负例之间不可重叠，未标注标签视为未知。示意行仅演示字段。

```json
{"id":"001","group":"work01","split":"train","r18":0,"positive":["hug"],"hard_negative":["kiss"]}
{"id":"002","group":"work02","split":"dev","r18":1,"positive":["nipple_play"],"hard_negative":["nipple_pull"]}
{"id":"003","group":"work03","split":"calib","r18":null,"positive":[],"hard_negative":["shibari"]}
```

在工程根目录运行已有清单检查器。第二条命令需要先把示例路径改为实际清单。

```powershell
$python = ".\应用工程\PicTagDemo\.venv\Scripts\python.exe"
& $python -X utf8 -B ".\模型蒸馏\scripts\hotfix9_samples.py" --self-test
& $python -X utf8 -B ".\模型蒸馏\scripts\hotfix9_samples.py" "D:\ArcanaData\manifest.jsonl"
& $python -c "import torch,onnxruntime as ort; print(torch.cuda.is_available(),ort.get_available_providers())"
```

## 3. 分级实验

1. 校正 EXIF 方向，透明图、长条图、动图和视频与端上解码对齐。Safety S 的输入名为 image，RGB 双线性缩放至 224×224，NCHW float32，数值 0～255。图内已有归一化和 softmax。输出 probabilities 为 NSFL、NSFW、SFW 三项，取第 2 列即下标 1。禁止把 NSFL 合并成色情信号、重复 softmax 或套用旧 Marqo 预处理。
2. 对照样例为全部像素 RGB 128 的纯灰图。官方 ONNX 以 CPU 跑出的结果约为 [0.03591837, 0.11616814, 0.84791344]。先做 PC 与 Android 对齐，差异大于 0.001 时检查前处理和算子。
3. 记录当前 0.50 基线和设置中的 0.40、0.65，开发集扫描阈值。比较仅调整阈值、Platt 校准以及带特征的线性探针。校准输入为 logit(clip(p, 1e-5, 1-1e-5))。人工标签充足时先仅用人工 BCE。若按样本排序已经足够好，选阈值即可，无须蒸馏。
4. 视频独立验收。现版极高置信度阈值 0.95，其他阳性需相距不超过 500 ms 的两个不同时间点。单峰会追加邻帧，未确认时进入内部复核。GIF 单独测试。完整视频按作品计分，覆盖短片、长片、静态片段、快速切镜及断点续跑。上述参数是起始值，不代表真实准确率。
5. 保存全年龄误报率、R18 漏判率、精确率、召回率、PR-AUC 和各画风混淆矩阵。希望达到精确率 95% 和召回率 90%，且同集优于基线。给出按作品分组的置信区间。达不到就保留通过验证的基线，不用盲测反复调阈值。

## 4. 行为蒸馏与端上导出

1. 分批运行教师。WD 与 Safety S 的尺寸、通道和归一化不同，严格遵循各自模型卡。先在 100～512 张上比对标签顺序、预处理与耗时，再扩大规模。GPU 每次只加载一个教师，批量从 4 开始，显存不足降为 2 或 1。把每个教师的 ID、版本、原始概率、有效位和样本 ID 存成可断点续跑的分片。
2. 先拟合人工基线。开发集中每标签教师表现足够好，才对未标注训练项加软标签。可从人工 BCE + 0.2 × 有效软标签 BCE 起步，各自按有效项归一。人工标记优先，教师冲突回流抽查，未知项不算负例。不要把同一个 Safety S 分数同时用作输入和唯一监督目标。
3. 用 APK 同版 Matto 448 Q8 提取 emb_sem 768 维及 emb_vis 1024 维，预处理严格复用 AutoTagger。两段各自 L2 归一化再拼接。拒绝零向量、非有限值、错误维度和错版特征。缓存 15,000 条 1792 维 FP32 特征约 103 MiB。Lite 与完整版分别训练，严禁混用特征。
4. 行为用 Linear(1792,K) 和 K 个独立 sigmoid。分级可用 Linear(1792,1)，可选额外加 safetyWeight × logit(p)。首轮 AdamW、学习率 0.001、weight decay 0.01、batch 128、最多 30 轮，连续 4 轮开发集无提升早停。至少三个种子，保存基线、软标消融和逐类指标。仅在全局特征不足时再评估局部特征，同时评估对移动端速度的影响。
5. 在 calib 上按类选阈值，建议正式动作达到精确率 90% 且召回优于旧版，难负例单独列误报。分级若选工作点 t，将偏置改为 b − log(t/(1−t))，使默认决策仍为 0.5。灵敏度设置另做回归。
6. 当前工程没有完整训练器。建议另建 `模型蒸馏/hotfix10/`，分别实现 prepare、teacher_infer、feature_cache、train、evaluate、export，先产出覆盖率报告和教师评估，再进行导出。每一步保存参数、随机种子、模型和输入清单哈希，以及可重跑命令。

### Android 读取协议

文件为 `assets/models/specialist_v1.json`。下面给出字段约定。正式文件必须含真实数字与完整数组。

| 字段 | 要求 |
|---|---|
| version / license | 1，MIT 或 Apache-2.0 |
| encoderSha256 | 64 位小写十六进制，必须与端上 Matto 权重吻合 |
| sources | 非空数组，每项有 id、license、sha256 |
| rating | 可选。weights 为 1792 项，bias 为浮点数，safetyWeight 为浮点数，threshold 固定 0.5。弃用 marqoWeight |
| actions | 可选。键必须来自 action_concepts.json，16～32 个有效项，每项含 1792 个 weights、bias、0.10～0.95 的 threshold |

至少包含分级或行为中的一项。当前一次只装一个编码器的头。发布前先用相同向量在 PC、Android 验证概率差不超过 0.0001，再用完整图片检查端到端。缺失、错版、损坏或未获授权的模型不得成为默认路径。

## 5. 交付与工期

首轮只交 1,500 张的分级结果、分画风误判清单、24 个候选的有效组数和四类试验对比。输出只引用匿名 ID。专门验证父类覆盖所有子类、排除条件、翻页、手动分级锁定、补索引不改变分级和标签、GIF 与视频抽帧、长任务暂停与恢复。离线运行，检查 APK 证书、版本、资产哈希和真机打标速度，建议相同设备吞吐回退不超过 5%。

按 15,000 张估算，首轮分级比对约 15～60 分钟，完整一轮计算约 3～10 小时。含工具开发、复核、端上接入和回归预留 3～7 天，收集和人工标注另计。用本机先跑 512 张，以实测吞吐重新估算总时长。不要把估时写成已完成的指标。

如果新头无收益，删除本次新增的专项资产并使用原有 Safety S 和 Matto。不要清空图库、重置阈值、覆盖人工分级或为了换模型重建整个数据库。
