# 08 · Wave2 蒸馏与量化踩坑实录（2026-12-12）

> 适用对象：后续接手 PicTag / Arcana 的 AI 代理与开发者
> 记录范围：Arcana Wave2 收尾轮（P2 一致性修复、P3a 512 精调、模块五 OCR、模块六蒸馏、三语文本塔）
> 一句话结论：**本轮 80% 的时间浪费在"误判根因"和"数据并行对称性"上，算法本身几乎没成为瓶颈。**

---

## 0. 三条最贵的教训（先看这个）

1. **"六维一致性掉到 0.697"不是导出 bug，是量化把 backbone 全变成 ConvInteger。**
   先用三方对比（PyTorch vs FP32-ONNX vs Q8-ONNX）把责任面切开，再动手改导出。我们一开始花了大量时间怀疑 `F.normalize` 的 `ReduceL2/Div` 链，实测 FP32 与 PyTorch **逐位一致（六头 cosine 全 1.00000）**，导出完全无罪。
2. **`proj_sem / proj_vis / proj_sp` 三个头从头到尾没被训练过。**
   判据极其简单：`weight.abs().max()` 是否**精确等于** kaiming 初始化边界。P2 是 `0.022097`、P3a 是 `0.025516`，与 `sqrt(1/fan_in)` 完全相等 → 说明一个梯度都没吃到。此前所有"排除投影头"的量化实验因此全部无效，因为误差在上游。
3. **DDP 里"两个 rank 都活着但步数不动"= 分片图像数不等导致集合通信死锁。**
   本轮在 512 精调和模块六蒸馏上各踩了 2~3 次，合计白跑约 90 分钟。修法只有一句话：**让数据流无限循环 + 用显式步数上限控制 epoch 长度**，绝不能让某个 rank 的数据迭代器先耗尽。

---

## 1. 量化方案选择矩阵（本轮实测数据）

P2（HGNetv2-B4@384，27.9M 参数）同一批 32 张真实 `val_calib` 图上的实测：

| 方案 | 体积 | `emb_sem` 均值/最差 | `emb_vis` 均值/最差 | ConvInteger |
| :--- | ---: | :--- | :--- | ---: |
| PyTorch vs FP32-ONNX | 107 MB | **1.00000 / 1.00000** | **1.00000 / 1.00000** | 0 |
| 动态量化（旧版） | 38.0 MB | 0.69735 / 0.53224 | 0.69894 / 0.52996 | **80** ❌ |
| 静态 QDQ（64 张校准） | 27.6 MB | 0.96038 / 0.90312 | 0.95820 / 0.89763 | 0 |
| weight-only per-channel | 27.0 MB | 0.97640 / 0.93581 | 0.97529 / 0.93344 | 0 |
| weight-only block-32 | 28.7 MB | 0.97941 / 0.94257 | 0.97838 / 0.94344 | 0 |
| ↑ + 补训缺失头 | 29.1 MB | **0.99637 / 0.98980** | 0.99442 / 0.98196 | 0 |
| ↑ + 1 epoch INT8 QAT | 29.1 MB | 0.99705 / 0.98976 | 0.99619 / 0.98551 | 0 |
| **↑ QAT + block-16（最终交付）** | **30.7 MB** | **0.99965 / 0.99841** | **0.99921 / 0.99303** | **0** |

### 由此得到的三条硬结论

1. **动态量化会把 Conv 变成 `ConvInteger`**——`onnxruntime.quantization.quantize_dynamic` 的 `op_types_to_quantize` 一旦包含 `"Conv"`，backbone 的每个卷积都会变成 `ConvInteger`，既违反移动端门禁，又是精度杀手。**必须显式校验 `ConvInteger == 0`，并把这个数字写进验收报告**（上一轮汇总文件曾把它误记为 0，导致结论完全反向）。
2. **INT8 权重 + FP32 激活（weight-only）是"小体积 + 高保真"的唯一可行档位。** 静态 QDQ 量化激活本可以在 27 MB 内落地，但 backbone 激活量化会把 768 维 embedding 压到 0.96 以下。
3. **误差放大器是 `pooled` 特征，不是投影头。** 把 `pooled`（2048 维均值池化特征）加成图输出后实测：per-channel int8 下 `pooled` 余弦只有 0.975，即约 22% 相对误差，投影头只是忠实继承。所以"把投影头保 FP32"提升只有 0.00005，纯属浪费 10 MB。

---

## 2. 未训练头的识别与补救

### 2.1 一行判据

```python
w = sd["proj_sem.weight"].float()
fan_in = w.shape[1] * (w.shape[2] * w.shape[3] if w.ndim == 4 else 1)
bound = math.sqrt(1.0 / fan_in)          # kaiming_uniform_(a=sqrt(5)) 的上界
print(w.abs().max(), bound, (w.abs() <= bound * 1.0001).float().mean())
# absmax == bound 且 100% 落在界内 → 这个头一个梯度都没吃到
```

对照：`head_d.0.weight` 的 absmax 是 `0.405983`（远超边界 0.022097），说明它确实训练过。**用这个判据在 30 秒内就能判断任何一个新头是否被写进了 loss。**

### 2.2 根因写法

```python
loss = loss_d + loss_j + 0.5 * smooth_l1(aes, zeros)   # ← proj_sem / proj_vis / proj_sp 不在任何一项里
```

`nn.Module` 里定义了模块 ≠ 参数会更新。**只要某个头的前向结果没有进入 `loss`，它就会永远停在随机初始化**，而 `load_state_dict(strict=False)` 会让这个错误静默通过。

### 2.3 补救成本极低（前提是教师特征已缓存）

不要重跑视觉教师！PicTag 的 `cache/global_embs.npz` 已经存了全部 222,511 张图的 `fgclip2_global(768)` / `dinov2_global(1024)` / `aesthetic_scores`，直接冻结 backbone 训头即可：

- 只训 4 个小头耗时 **≈16 分钟 1 epoch**（222 img/s，bs64，12 workers）
- 训完 `sem_cos` 从 v1 的 0.8574 → **0.9011**，`vis_cos` 从 0.7625 → **0.8203**

### 2.4 顺带发现的隐藏坑：`v1` 的 `aes` 头是退化的

P2 的 loss 里有 `smooth_l1(aes, zeros)`，等于把美学分训练成常数 0。**凡是"结构性占位"的头，指标必须在报告里标注为无效**，不能算作能力项。

---

## 3. 数据并行（DDP）死锁：本轮最贵的一课

### 3.1 现象

- 训练日志停在某个 step 不动（512 卡在 1530/1692，蒸馏卡在 2040/2256）
- 两个 rank 进程都在（`R`/`S` 状态），GPU0 显示 100%、GPU1 显示 0%
- 无任何报错，日志只剩一条无关的 `barrier` warning

### 3.2 根因

`IterableDataset` 按 **rank 切片** 后，各 rank 拿到的 tar 分片**图像数不相等**：

```python
names = names[self.rank::self.world]   # rank0 拿 22 个 tar，rank1 也拿 22 个，但大小不同
```

先跑完的 rank 退出 `for batch in loader` 循环，去等下一个集合通信（`AllReduce` 或 `barrier`），而另一个 rank 还在 `backward()` 里等它的 AllReduce —— **双方永久互等**。

### 3.3 修法（唯一可靠写法）

```python
# 数据侧：分片列表无限循环，迭代器永不耗尽
def __iter__(self):
    while True:
        names = self._tars()
        if not names:
            return
        for tp in names:
            ...
            yield pid, x

# 训练侧：用显式步数上限决定 epoch 长度，两个 rank 步数严格相等
for it, batch in enumerate(loader):
    ...
    if step >= epoch * steps_per_epoch:
        break
```

配套要点：
- **不要**在 epoch 内额外加 `dist.barrier()`（会把不对称暴露成死锁而不是报错）
- `steps_per_epoch = (len(rows) // world) // (micro_batch * grad_accum)` 要向下取整留余量
- 若必须做「epoch 内验证」，验证也要按 rank 对称执行，否则同样死锁

### 3.4 另一个相关的 DDP 报错

```
RuntimeError: Expected to have finished reduction in the prior iteration ...
Parameter indices which did not receive grad for rank 0: 340 341
```

指的是**声明了 `requires_grad=True` 却未参与 loss 的参数**。本轮两个具体来源：
- ConvNeXt 的 `backbone.head.norm`（我们自己 `mean((2,3))` 池化，没走 `forward_head`）
- `proj_sp`（当时没有 sp 教师）

修法：**冻结它们**（`requires_grad=False`），DDP 就不会再追这些参数；比开 `find_unused_parameters=True` 更快，也更诚实。

---

## 4. 损失函数与采样：别为了速度牺牲负样本压力

### 4.1 P2 标签质量差的真因不是 loss，是骨干上限

| 阶段 | F1 | 平均预测标签数 | mAP |
| :--- | ---: | ---: | ---: |
| 原始（软教师 BCE 为主 70%） | 0.1538 | 81.3 | 0.1146 |
| 硬标签 ASL 重训 e2 | 0.3533 | 37.5 | 0.3386 |
| 同上 e4 | 0.3501 | 24.4 | 0.3439 |
| 同上 e5 | 0.3601 | 39.9 | 0.3525 |
| 从 Mondo 蒸馏后（模块六） | **0.3036**（1800 张子集口径不同） | 30.8 | — |

ASL 把 F1 从 0.154 拉到 0.36、把过自信（81 个预测）压到 24 个，**但 e2 之后完全平台化**。冻结骨干的线性头不可能突破骨干特征，想上 0.55 必须解冻骨干重训。

### 4.2 阈值扫描一定要扫到 0.99，并同时看 mAP

只扫到 0.90 会得出"最佳阈值 0.77"这种误导性结论。正确做法是同时输出 **mAP（无阈值的排序质量）**：本轮 mAP 0.1836 直接证明"排序本身就弱"，从而排除了"只是 logit 虚高"的可能，也就排除了温度缩放/bias 校准这条路（实测 bias −1.0 后 F1 反而降到 0.2178）。

### 4.3 负样本子采样是有代价的

`gather` 型 ASL（每行只取正样本 + 采样负样本）比全词表快约 10 倍，但 P2 的问题恰恰是**负类压力不足**。最终结论：**全词表 22000 维 bf16 ASL 在 4090 上只要毫秒级，没有必要为了速度妥协精度**。真正该做的是把特征整块留在显存、用 GPU `randperm` 切 batch，而不是削负样本。

---

## 5. 工程细节坑（每条都真实卡过人）

| 坑 | 现象 | 修法 |
| :--- | :--- | :--- |
| **`persistent_workers=True` + `pin_memory=True`** | `RuntimeError: Pin memory thread exited unexpectedly` | 训练脚本里**不要开** `persistent_workers`，或改用驻留显存的数据流 |
| **mmap 随机索引** | 每批 2048 行随机读 4 KB，磁盘竞争下每步数秒 | 特征不大时**整块读进内存/显存**；1 TB RAM 机器上 1.8 GB 缓存毫无压力 |
| **`TextDataset` 裁剪后 Unigram 缺 `unk_id`** | `Exception: Encountered an unknown token but unk_id is missing` | `Unigram(vocab, unk_id=<unk 的下标>)`，并在裁剪时保留 `<unk>` |
| **transformers 5.x + `trust_remote_code=True`** | tokenizer 走慢速转换路径，报缺 sentencepiece/tiktoken | ModelScope 镜像上**去掉** `trust_remote_code`，`tokenizer.json` 能直接当 fast tokenizer 加载 |
| **ModelScope 目录结构** | `from_pretrained(父目录)` 找不到 tokenizer | 真实路径是 `.../model/snapshots/<rev>/`，要用 glob 解析到快照目录 |
| **`adaptive_avg_pool2d` 无 ONNX symbolic** | `SymbolicValueError: input size not accessible` | 用 `F.interpolate(size=(7,7), mode="bilinear")`；**注意 `mode="area"` 内部就是走 adaptive，等于没换** |
| **O(N²) 全量验证** | `dev_eval` 算 26,714×26,714 相似度矩阵，单次申请 7.98 GiB → OOM | 验证必须分块（按 query 分块算 top-k），不要一次性 `E @ T.t()` |
| **大 batch 训小模型也会 OOM** | e5-small 在 bs2048×64 token 下 OOM | e5 这类小模型 bs 512 就够；显存瓶颈往往是 `autocast` 下的临时张量而非权重 |
| **PowerShell 改写非 ASCII 源文件** | `Get-Content`/`Set-Content` 往返把日文串变成乱码 → `SyntaxError: unterminated string literal` | 非 ASCII 文件**一律不用 shell 改**，用编辑工具或 base64 传输 |
| **缓存骨干与训练权重不同源** | 缓存评估 F1 0.1538，ONNX 实测 0.2193，对不上 | 抽特征用的 checkpoint 必须与训练加载的 checkpoint **严格同一份** |
| **教师在线前向 vs 预缓存** | 每个 epoch 重跑 ConvNeXt-L@512 教师，模块六慢 3~5 倍 | 一次性把教师输出（Top-K 软标签 + emb + aes + sp）抽进内存缓存，之后学生纯训 |

---

## 6. 一步到位的工作流（复盘后推荐）

1. **切开责任面**：PyTorch vs FP32-ONNX vs Q8-ONNX 三方对比，先证明导出是否忠实。
2. **查未训练头**：`absmax == kaiming bound` 判据扫一遍所有头。
3. **补训缺失头**：用已缓存的教师特征，冻结 backbone，只训头（分钟级）。
4. **选量化档位**：weight-only block-16/32 为主，`ConvInteger/MatMulInteger/fp16_cast` 三个零门禁必须显式断言。
5. **不够就 QAT 一轮**：训练时对权重做 straight-through 伪量化，1 epoch 可把 min cosine 从 0.989 顶到 0.999。
6. **验收看业务指标**：F1 / Top-K / mAP / R@10，而不是只看逐维 cosine。
7. **导出后必须核对体积与算子门禁**，并把数字写进汇总文件——**不要手工抄写"ConvInteger==0"**。

---

## 7. 本轮各模块最终数据（留档对照）

| 模块 | 产物 | 体积 | 关键指标 |
| :--- | :--- | ---: | :--- |
| Arcana-Matto v2（归档） | `arcana_matto_v2_q8.onnx` | 30.7 MB | `emb_sem` 0.99965/0.99841、`emb_vis` 0.99921/0.99303、F1 0.2201 |
| Arcana-Matto v2.1（交付） | `arcana_matto_v2_1_q8.onnx` | 32.2 MB | `emb_sem` 0.99968/0.99876、`sp_64` 0.99934/0.99831、F1 0.3036 |
| Arcana-Mondo v2（交付） | `arcana_mondo_v2_q8.onnx` | 209.7 MB | `emb_sem` 0.99994/0.99987、**F1 0.5204** |
| Arcana-Mago v1（三语文本塔） | `arcana_text_tower_q8.onnx` | 38.0 MB | parity 0.99207、dev_cos 0.8302、英文 R@10 0.948 / 中文 0.236 / 日文 0.264 |
| 模块五 OCR | PP-OCRv4 + manga-ocr | 15 MB + 126 MB | 中文 recall 1.0；竖排日文 `おはようございます` recall 1.0 |

**未达标项（如实留档）**：P2/Matto 的标签 F1 仍显著低于 v1（0.634）；中日文跨模态 R@10 只有英文的 1/4；P3a 512 精调因死锁停在 82.7% 步数（loss 与 sem_cos 早已平稳）；Fortuna v2 侧挂适配器因 Danbooru 与 JTP 角色标签不同源（训练集仅 132 张命中）未启动。
