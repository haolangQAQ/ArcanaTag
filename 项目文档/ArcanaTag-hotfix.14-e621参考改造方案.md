# ArcanaTag hotfix.14 — 参考 e621 的标签体系与打标流程改造方案

> 适用版本：`ArcanaTag 1.0.0-hotfix.14`（versionCode 160，源码 `应用工程/PicTagAndroid`）
> 文档性质：方案建议，未改动任何代码；所有现状描述均以 hotfix.14 源码为准。
> 参考对象：e621 站点的标签分类法（category 0/3/4/5）、"人数 → 性别 → 物种"的主体标注顺序、以及通用视频打标的 1 fps 抽帧实践。

---

## 0. 一句话结论

hotfix.14 已经把「e621 辅助头默认关闭、身份证据门控、人数标签互斥、单 panel 翻盘加严」做进了流程，但**主体判定仍然是"平铺多标签各自过阈值 + 少量后处理"**，缺少 e621 式的**结构化分类**与**逐角色槽位（slot）约束**；视频抽帧仍是**固定帧数**而非按时间均匀。本文给出三件事的落地方案：

1. **标签类别**：给 `taxonomy.json` 补 e621 兼容的数值类别 `0/3/4/5`（general / copyright / character / species），并保留现有中文分组做展示层。
2. **主体流程**：新增「人数 → 每角色性别 → 每角色物种」三阶段解析器 `SubjectSlots`，从"标签集合"改为"角色槽位集合"，硬约束"单人图只能有一个主性别、一个主物种"。
3. **视频抽帧**：用 **1 fps 网格**（带上下限与长视频降采样）替代 `8/12/6/5` 固定帧数；时序聚合改为按槽位做时间加权投票。

---

## 1. e621 可借鉴要点（结论先行）

| e621 做法 | 对本项目的含义 |
|---|---|
| 标签有 9 个 category，数值编号：0 general / 1 artist / 2 contributor / 3 copyright / 4 character / 5 species / 6 invalid / 7 meta / 8 lore | 先落地用户指定的 **0/3/4/5** 四个：general、copyright、character、species |
| general 定义最宽：人数（solo/duo）、性别（1girl/1boy）、姿势、场景、动作都在 0 | 现有 `solo/1girl/1boy` 归 0 是**正确**的；不要把它们挪到 4/5 |
| character（4）是"具名角色"（hatsune_miku），species（5）是"物种/种族"（wolf、fox、furry） | 现有 `tag_type=character`（2828）和 `species`（1185）映射即可；`copyright`（48）映射 3 |
| TWYS：只标画面可见的 | 单角色中出现互相矛盾的性别/物种标签应视为**视觉证据冲突**，取最强证据，而不是全部保留 |
| 标签关系先 alias 后 implication，可链式展开 | 可以做本地 alias 表 + 轻量 implication（如 `wolf → canid → mammal`），用于统一物种与去重显示 |
| 每个标签独立阈值 + 类别可分别设阈值（WD 系 general 0.35 / character 0.85） | 现有 `threshold`/`thresholdOverrides` 已具备，补"按类别默认阈值 + 类别内上限" |
| 系统自动元标签（hi_res、宽高比、`short_playtime`/`long_playtime`、`sound`/`no_sound`、`animated_png`） | 由文件元数据生成，不交给分类器；本条项目已有部分（animated_gif），可补时长/音频 |
| 视频无官方自动 tagger，社区做法是抽帧 + 逐帧图像模型 + 时序聚合 | 与我们的方向一致；抽帧节奏改成 1 fps 更贴近"按秒覆盖" |

> 说明：e621 官方打标签是人工众包 + alias/implication 规则，没有部署站内 AI 自动打标；"模型"来自社区（e6tag、JTP/Hydra、DINOv3 Tagger、WD 系列）。本项目本身用的 WD ConvNext / Arcana-Matto 就是同一族技术路线，所以借鉴重点放在**分类体系与流程约束**，而不是换模型。

---

## 2. 现状盘点（hotfix.14 代码事实）

### 2.1 标签类别

`app/src/main/assets/taxonomy.json`：**12,639** 条目，已有 `tag_type` 字符串字段：

| `tag_type` | 数量 | 对应 e621 category |
|---|---:|---:|
| general | 8,578 | 0 |
| character | 2,828 | 4 |
| species | 1,185 | 5 |
| copyright | 48 | 3 |

另一个字段 `category` 是**中文展示分组**（身体与服装 3678、动漫角色 2876、通用 2787、人物与兽人 1557、场景与情境 736、行为与癖好 568、姿势与表情 437），它同时被 `specificityBonus` 用于排序加权。**当前没有数值类别字段，也不存在 category 级的过滤/统计语法。**

### 2.2 主体判定现状

- `SubjectPolicy.kt`：用 `femaleIds`/`maleIds` 硬编码集合判断性别标签（其中包含 `furry_female`、`furry_male`、`e621_female` 等复合标签）；用 `species()` 判断物种；`confirmed` = `furry ≥ 0.50` 且 `snout/pawpads/body_fur/claws` 任一 ≥ 0.35。
- `FrameEvidence.resolve()`（`FrameEvidence.kt:34-74`）：只对**总人数标签**（no_humans/solo/e621_duo/e621_trio/multiple/e621_group）与**性别计数标签**（1boy/1girl/2boys/2girls…）做互斥和子集约束（`subsets[rule] <= total`）。**对物种没有任何"唯一性"约束**——只要 `SubjectPolicy.accepts()` 通过，`wolf`、`fox`、`cat`、`dragon` 可以同时出现。
- `TagCatalog.mapScoresDetailed()`（`TagCatalog.kt:134-264`）：所有词条独立取分、独立过阈值；末尾 `FrameEvidence.resolve(matched)`。JTP 身份类标签有门控（`wdBest>=0.10 || confirmed || !identityLabel`），但开启后仍可能与 WD 叠加出多个物种/性别。
- `applyGenderAndPokemonArbitration()` 只处理 `male_only/female_only` 互斥、宝可梦版权 veto，不解决普通多物种。
- 视频聚合（`AutoTagger.kt:1349-1357` 与 `1834-1842`）：跨帧取 `max(tagScores)`、`tagHits` 计数，过滤后喂给 `FrameEvidence.resolve(supported, dominant)`；`dominant` 由 `FrameEvidence.dominantCount()` 按时间中点覆盖区间选一个总人数标签。**跨帧仍是"标签并集 + 单个人数标签"，没有逐槽位投票。**

**这解释了用户反馈的两类错误**：

| 现象 | 直接原因 |
|---|---|
| 单角色图出现多个物种 | `resolve()` 对 species 无唯一性约束，`confirmed` 后所有过阈值物种都保留 |
| 单角色图出现多个性别 / 男女共存 | 性别走 `max` 比较 + 0.12 边际，`furry_male` 等复合标签与 `1girl/1boy` 并行打分，边界带轻微波动就会同时通过；`multiple` 无精确总数时仅靠 0.50/0.65 启发式 |
| 人数判错 | 总人数只在 `solo/duo/trio` 间取 `max`，`multiple/group` 无精确数时不校验性别计数上限；短/长视频固定抽帧少，主体证据不稳 |

### 2.3 视频抽帧现状

`TaggingOptions.kt:149-158`：

```kotlin
val videoFrameCount: Int get() = if (videoKeyframes) 8 else 12

internal fun videoFrameBudget(durationMs: Long): Int = when {
    mode != TaggingMode.FAST || !videoKeyframes -> videoFrameCount
    durationMs in 1L until 15_000L -> 5
    durationMs in 15_000L until 90_000L -> 6
    else -> videoFrameCount   // 8
}
```

`AutoTagger.kt:1946-1952`：

```kotlin
private fun sampleTimesUs(durationMs: Long, frameCount: Int): List<Long> {
    if (durationMs <= 0) return listOf(0L)
    val lastUs = (durationMs * 1000 - 1)
    return (0 until frameCount).map { i -> (i / (frameCount - 1) * lastUs).toLong() }.distinct()
}
```

- 无论视频是 3 秒还是 3 分钟，FAST 档都只抽 5/6/8 帧，均匀铺满整个时长。短视频抽得过密、长视频抽得过疏。
- 长视频（≥`LONG_VIDEO_MS` = 300 000 ms）会额外做 `videoSamplePlan()` 场景探测（`(uniform.size-1)*3+1` 个低分辨率签名），在 8 帧基准上只补 4 个探针，覆盖仍然很低。
- GIF 走同一套 `videoFrameCount`（`AutoTagger.kt:1182-1183`）。
- `VideoCheckpoint` 已支持长视频分段（`SEGMENT_FRAMES = 3`），但分段粒度绑定固定帧数。

---

## 3. 改造一：标签类别编号 0 / 3 / 4 / 5

### 3.1 类别定义（与 e621 对齐）

| code | e621 名 | 中文 | 本项目现有 `tag_type` | 含义 | 示例 |
|---:|---|---|---|---|---|
| 0 | general | 通用 | `general` | 不属于其他类的一切（含人数、性别、姿势、动作、场景、物件） | `solo`, `1girl`, `1boy`, `looking_at_viewer` |
| 3 | copyright | 作品/IP | `copyright` | 作品、系列、公司 | `copyright_pokemon`（宝可梦） |
| 4 | character | 角色 | `character` | 具名角色 | `hatsune_miku`（初音未来） |
| 5 | species | 物种 | `species` | 物种/种族/形态 | `wolf`, `fox`, `furry`, `dragon` |

> 暂不引入 1 artist、2 contributor、6 invalid、7 meta、8 lore。以后若做 "画师/元标签"，按同一模型扩展即可。注意 e621 把 `1girl/1boy/solo` 归 0（general），不要因为"它们是主体标签"就归到 4/5。

### 3.2 数据模型

`TagRule` 增加数值类别，并保留旧字段过渡：

```kotlin
enum class TagCategory(val code: Int, val e621Name: String, val zh: String) {
    GENERAL(0, "general", "通用"),
    COPYRIGHT(3, "copyright", "作品"),
    CHARACTER(4, "character", "角色"),
    SPECIES(5, "species", "物种");

    companion object {
        fun fromCode(code: Int) = entries.firstOrNull { it.code == code } ?: GENERAL
        fun fromLegacy(type: String) = when (type) {
            "copyright" -> COPYRIGHT
            "character" -> CHARACTER
            "species" -> SPECIES
            else -> GENERAL
        }
    }
}

data class TagRule(
    // ...现有字段...
    val tagCategory: Int = TagCategory.fromLegacy(tagType).code, // 0/3/4/5
)
```

`taxonomy.json` 每条补一个字段（建议 `tag_category`，与 `tag_type` 并存）：

```json
{ "id": "wolf", "zh": "狼", "tag_type": "species", "tag_category": 5, ... }
{ "id": "hatsune_miku", "zh": "初音未来", "character": true, "tag_type": "character", "tag_category": 4, ... }
{ "id": "copyright_pokemon", "zh": "宝可梦（作品）", "tag_type": "copyright", "tag_category": 3, ... }
{ "id": "solo", "zh": "单人", "tag_type": "general", "tag_category": 0, ... }
```

迁移脚本（一次性）：读取现有 `tag_type` → `tag_category`；校验分布仍为 `0:8578 / 3:48 / 4:2828 / 5:1185`（共 12639），并对 `character==true` 与 `tag_type=="character"` 做一致性断言。

### 3.3 读取与兼容

`TagCatalog.fromJson()`：`tagCategory = obj.optInt("tag_category", TagCategory.fromLegacy(obj.optString("tag_type", defaultType)).code)`；`TagRule.tagType` 继续保留（很多地方仍在用：`SubjectPolicy`、`ActionRules`、`MediaRepository`、`SpecialistHeads`、`TagComponents`），后续再逐步切到 `tagCategory`。

### 3.4 展示、筛选、搜索

- `TagComponents.kt:113` 的 chip 颜色/徽标改为按 `0/3/4/5` 取色（4 类各一色，别再用 7 个中文分组当主色）。
- 搜索/过滤加语法：`cat:0`、`cat:3`、`cat:4`、`cat:5`（或 `category:general` 等别名），解析在 `MediaQueryBuilder` / `GallerySearch` 现有 tag 过滤路径里加一个分支。
- 导入/导出标签字符串支持 e621 前缀：`species:wolf`、`character:hatsune_miku`、`copyright:pokemon`、`general:solo`（内部仍存 id，前缀仅用于交换格式）。
- 标签管理页显示"类别"时显示 `类别名 + 编号`（如 `物种 ⑤` 或 `物种 · 5`）。

### 3.5 按类别设阈值（呼应 e621 / WD 实践）

现有 `thresholdOverrides` 是逐标签的；补一层**类别默认**（在 `mapScoresDetailed` 的 `threshold` 计算里，`definition.threshold` 缺省时）：

| 类别 | 建议默认 | 理由 |
|---|---:|---|
| 0 general | 0.35 | 覆盖广，允许高召回，靠 `specificityBonus` 排序 |
| 3 copyright | 0.60 | 作品判断影响大，宁缺毋滥 |
| 4 character | 0.78（现有 minFloor 0.55） | 具名角色是高精度标签，现有逻辑已有 floor，可保留 |
| 5 species | 0.55（兽人 `furry` 可保留 0.25 起步 + `confirmed` 解剖证据门控） | 物种是核心但易冲突，靠 3.x 的 slot 约束兜底 |

---

## 4. 改造二：主体识别三阶段流程（人数 → 性别 → 物种）

### 4.1 设计原则

1. **先结构化，再出标签**：模型原始分只作为证据；最终输出的 `solo/1girl/wolf/...` 必须由"角色槽位列表"反推出来，而不是把每个标签独立过阈值。
2. **槽位数 = 人数**：人数是权威先验。`solo` ⇒ 恰好 1 个槽位；`duo` ⇒ 2；`trio` ⇒ 3；`multiple/group` ⇒ ≥2 且不详（槽位数上限 = 检测到的人脸/人物数，没有则保守 1 个"复合主体"）。
3. **每槽位最多 1 个主性别、1 个主物种**：这是解决"单人图多性别多物种"的硬约束。
4. **证据不足就留白**：宁可少标，不要为了填满槽位编造性别/物种。`ambiguous_gender`/`unknown_species` 作为显式兜底，而非默认。
5. **TWYS**：全部从当前画面证据来（模型分 + 确定性的计数/检测证据），不跨帧、不跨图借设定。

### 4.2 新的中间表示

```kotlin
enum class Gender { MALE, FEMALE, AMBIGUOUS, UNKNOWN }

data class SubjectSlot(
    val index: Int,
    val gender: Gender = Gender.UNKNOWN,
    val genderConfidence: Float = 0f,
    val species: String? = null,        // 主物种 id，如 "wolf"；null = 未知
    val speciesFamily: String? = null,  // 物种族，如 "canid"；用于去重与层级
    val speciesConfidence: Float = 0f,
    val isFurry: Boolean = false,
)

data class SubjectResolution(
    val total: Int?,                 // 0/1/2/3/4/5/6+，null = 多人但未知
    val totalTagId: String?,         // 最终人数的来源标签
    val slots: List<SubjectSlot>,
    val contested: Boolean = false,  // 存在冲突、已按规则降级
)
```

### 4.3 Stage A：确定人数

输入：`matches`（过阈值的候选，含 score）+（视频时）每帧 `countSamples`。

规则（按顺序）：

1. **候选收集**：总人数类 `no_humans(0) / solo(1) / e621_duo(2) / e621_trio(3) / multiple(≥2 未知) / e621_group(≥4 未知)`。
2. **唯一胜出**：取分数最高的总人数标签为 winner；平票时优先级 `no_humans > solo > duo > trio > multiple > group`（更保守/更具体的优先，避免把单人抬成多人）。
3. **`no_humans` 特判**：若 `no_humans ≥ 0.50` 且高于所有人相关标签（`solo/1girl/1boy/...`）的最高分，则 `total = 0`，**清空全部性别/物种/人数>0 标签**，只保留 `no_humans`+场景标签。
4. **补充推导**：若没有任何总人数标签过阈值，但性别计数类标签（`1girl/2boys/...`）有明确过阈值的，则用它们推导 `total`：`total = Σ 各性别计数`（只在各性别最多一个计数标签时成立）；推不出来则 `total = null` 且不输出任何人数标签（宁缺）。
5. **无证据也输出**：若 `total = 1` 但没有任何性别证据，允许只出 `solo`；性别保持 `UNKNOWN`，不出 `1girl/1boy`。
6. **互斥**：最终只保留 winner 一个总人数标签；其余全部移入 borderline 或丢弃。
7. **视频**：用**帧级投票**而不是"全剧并集后的最大值"——每帧产生一个 `countVote`，按时间中点区间加权（复用 `dominantCount` 的覆盖区间思想），winner 必须在 ≥2 个不同帧（或 ≥ 25% 时长覆盖）中出现；`framesSeen < 4` 时放宽到 ≥1 帧；单帧峰值（仅 1 帧命中且非 `STRONG`）不确认多人。

### 4.4 Stage B：每个角色的性别

输入：总人数 `total` + 性别计数标签（`1girl/2girls/.../6+boys`）+ generic 性别分（`male/female/furry_male/furry_female/...`）+ 可选逐框检测。

**B1. 性别构成优先取"按性别的计数标签"**（它们是显式计数，比 generic 可信）：

- 候选：男性计数（`1boy..6+boys, multiple_boys`）与女性计数（`1girl..6+girls, multiple_girls`），**每性别只允许一个**（hotfix.14 已实现，保留）。
- 约束：`subsets[tagId] ≤ total`。
- 若两侧都有计数：要求 `男性计数 + 女性计数 ≤ total`，否则把较弱一侧降级（<0.5 或低于较强侧 0.65 → 丢弃，沿用 hotfix.14 的 multiple 口径）；`total` 已知且两者之和 > total 时，保留与 `total` 差值更小、分数更高的一侧。
- 由计数生成槽位：例如 `total=2 + 1girl + 1boy` ⇒ 槽位 `[FEMALE, MALE]`；`total=2 + 2girls` ⇒ `[FEMALE, FEMALE]`；`total=2 + 1girl` ⇒ `[FEMALE, UNKNOWN]`（第二人不编造性别）。
- **`total=1` 特判（核心修复）**：只允许一个性别计数标签（`1boy` xor `1girl`）；若两者都过阈值，取分数高者，另一个丢弃/入 borderline；`furry_male`/`furry_female` 这类复合性别标签在单槽位下也只能保留与数值性别一致的一个（或直接由 Stage C 的物种 + 本阶段的 gender 重新合成）。

**B2. 没有计数标签时才回退 generic**：

- `male` / `female` / 性别化兽人标签取 max 作为 side score。
- `total = 1`：`keepMale` 要求 `male ≥ 0.50` 且 `male − female ≥ 0.12`；反之亦然；二者都不满足 ⇒ `UNKNOWN`（不要 `ambiguous_gender` 除非画面确实无法判断且分数高）。
- `total ≥ 2`（已知或未知）：若只有一侧 ≥0.50 且另一侧 <0.50 → 全部槽位该性别；若两侧都 ≥0.50 且接近（差值 <0.12）→ 已知 `total` 时按计数分配（无计数则 `UNKNOWN` 或一侧一半），未知时最多各占一部分且 `contested=true`；若一侧 ≥0.50 而另一侧 <0.50×0.65 → 只保留强侧。

**B3. 出口标签**（由 slots 反推，而不是模型直接输出）：

- 总人数标签：Stage A 的 winner。
- 性别计数标签：统计 slots 的 `FEMALE` 数 `f`、`MALE` 数 `m`：`f>0` 生成 `1girl/2girls/.../6+girls`（若 `total` 未知多人用 `multiple_girls`）；`m` 同理；`f=m=0` 不生成性别计数标签。
- `ambiguous_gender`：仅当 `total == 1 && gender == UNKNOWN` 或 (`total ≥ 2` 且全部 `UNKNOWN`) 且原始 `ambiguous_gender` 分 ≥ 其阈值；**`no_humans` 或 PHOTO 域一律不出**（保持 hotfix.14）。
- 复合标签（`furry_male`、`e621_female_anthro` 等）：只在对应槽位 `isFurry=true` 且 gender 匹配时由 Stage C 合成，不独立从模型分输出。

### 4.5 Stage C：每个角色的物种

输入：Stage B 的 slots + 物种候选分（WD `species`；JTP 仅在 `confirmed` 或 WD 证据支持下，沿用 hotfix.14 门控）+ 可选逐框检测。

**C1. 物种层级/族（用于"唯一主物种 + 允许祖先"）**

维护一份小表（可从现有 `taxonomy.json` 的 `species` 条目 + 命名规则生成，人工校对）：

| 族（family） | 成员（示例） |
|---|---|
| canid | wolf, fox, dog, canine, canid |
| felid | cat, lion, tiger, feline, felid |
| ursid | bear |
| equine | horse, pony, equine |
| bovine | cow, bull, bovine |
| cervid | deer |
| dragon | dragon, wyvern, drake |
| shark/fish | shark, fish, … |
| reptile/scalie | lizard, snake, crocodile, scalie |
| pokemon | pikachu, eevee, lucario, …（沿用 `pokemonSpecies`） |
| 形态/域 | furry, anthro, feral, humanoid, human, taur, robot, alien |
| 其他 | 其余 species 条目各成单例族（同族 = 自身） |

**C2. 先判"域"**：`confirmed`（furry 解剖证据成立）→ 该槽位 `isFurry=true`，物种只能从 furry/anthro/feral/scalie/具体物种里选；否则可考虑 human/humanoid（非 PHOTO 域）；**同一槽位 `human` 与 `furry*` 互斥**，谁分高谁留。

**C3. 每槽位取唯一主物种**：

1. 每个候选物种取自己的分数（`wdBest`，JTP 门控后）。
2. 按 `speciesFamily` 归并：同族内只保留分数最高的成员（如 `wolf` 0.82 vs `canid` 0.78 → 保留 `wolf`，`canid` 可作为 implication 附加显示但不算独立物种）。
3. 跨族排序，取 top-1 为主物种，且需满足：
   - `score ≥ threshold(该标签)`；
   - 若 top-2 与 top-1 分数差 `< 0.08` 且 top-2 也过阈值 → 视作不确定：只有当两族共享一个上层形态（都属 furry/anthro）时可保留 top-1 并 `contested=true`，否则**不标具体物种**（宁可 `unknown_species`/留空）。
4. 其余候选全部移入 borderline（不是 matched）。
5. 无候选过阈值 ⇒ `species=null`（可出 `unknown_species` 仅当明确有兽人证据但认不出物种）。

**C4. 多角色（`total ≥ 2`）的槽位绑定**：

- **有逐框检测**（`C4AnimeFace` 的 box、`extractDetailCrops` 的裁剪、或未来接入人物检测）：每个框单独跑物种/性别分类，把结果绑定到对应 slot；每个 slot 仍受 C3 唯一性约束。
- **无逐框检测**：**不要假装能绑定**。退化为"集合约束"：
  - 输出物种数 ≤ `min(total, 槽位数)`（例如 duo 最多 2 个主物种）；
  - 若模型给出 3 个不同族的高分物种但 `total=2` → 取分数最高的 2 个，其余降级；
  - `solo` 时一律只取 1 个主物种（**直接修复单人图多物种**）。
  - 在结果里标记 `perSlotBound=false`，UI 用"主体：2 人（物种：狼、狐）"而不是强配。

**C5. 出口标签**：`slots` 反推物种标签：
- 每个非空 `slot.species` 出一个匹配（去重）；
- 复合标签按需合成：`isFurry + MALE` → `furry_male` 等（仅当原词表有该规则且分数支持）；
- `furry` 若 `confirmed` 且任一槽位 `isFurry` 则保留；
- 不输出与最终 slots 冲突的物种。

### 4.6 Stage D：一致性校验（最后的硬闸门）

放在 `mapScoresDetailed` 末尾、`FrameEvidence.resolve` 的位置（建议**替换**而不是叠加，避免两套逻辑打架）：

| 校验 | 规则 |
|---|---|
| no_humans 独占 | `total==0` ⇒ 所有 gender/species/count>0 标签移除 |
| 人数唯一 | 总人数标签恰好 1 个（或 0，若无法确定） |
| 性别计数 ≤ total | 各性别计数之和 ≤ total；`total=1` 时性别计数标签 ≤1 个 |
| 单人唯一性 | `total==1` ⇒ `1boy` xor `1girl`（至多 1 个）；主物种 ≤1 个（非空） |
| 性别-物种一致 | `furry_male`/`furry_female`/`e621_*_anthro` 只在对应槽位存在时才保留 |
| 域互斥 | 同槽位 `human` 与 `furry*` 不同时出现；PHOTO 域不输出 anthropomorphic 物种（保留现有 `allow`） |
| 冲突降级 | 任何冲突的弱侧一律移入 borderline，**绝不同时 matched** |
| 日志 | `TaggingDiagnostics` 记录 `subject_conflict`、人数来源、被降级标签，用于回归统计 |

### 4.7 接入点（文件级）

| 文件 | 改动 |
|---|---|
| `data/tagging/SubjectPolicy.kt` | 保留 `confirmed`/`allow`/`identityLabel`；新增 `SpeciesTaxonomy`（家族表）与 `SubjectResolver`（Stage A–D） |
| `data/FrameEvidence.kt` | 保留 `subsets/exact/detailProbesMs/scenePlan/dominantCount`；`resolve()` 改为委托 `SubjectResolver.resolve()`（或新函数 `resolveSubjects`，旧函数标 deprecated 给旧测试） |
| `data/TagCatalog.kt` | `mapScoresDetailed` 末尾改调 `SubjectResolver`；修复 `multiple/e621_group` 无精确总数时的上限校验（`total==null` 时不要跳过子集检查，按 unknown-multi 分支处理）；输出 `SubjectResolution`（可挂在 `TagMapOutput` 新字段） |
| `data/AutoTagger.kt` | 视频/GIF 聚合从"并集"改为"帧级 slots 投票"；`dominantCount` 保留为人数投票的一种；`buildJtpScoreMap` 不变 |
| `data/Unused? `|（无） |
| `data/TagComponents.kt` | chip 按 `tagCategory` 着色；主体汇总可显示 `solo · 1girl · wolf` 的槽位摘要 |
| `assets/taxonomy.json` + 生成脚本 | 每条补 `tag_category` |
| 测试 | 新增 `SubjectSlotResolverTest`，扩展 `SubjectPolicyTest` |

### 4.8 必须新增的回归用例（对应"单人图多性别/多物种"）

```kotlin
// 1) 单人图：多个物种同时高分 → 只保留 top-1 主物种
@Test fun soloKeepsOnlyOnePrimarySpecies() {
    val ids = labels(mapOf("solo" to .92f, "furry" to .90f, "pawpads" to .60f,
        "wolf" to .86f, "fox" to .80f, "cat" to .62f, "dragon" to .55f))
    assertEquals(setOf("solo", "furry", "wolf"), ids) // 其余入 borderline
}

// 2) 单人图：1girl + 1boy 同时高分 → 只留更强的一个
@Test fun soloNeverEmitsBothGenders() {
    val ids = labels(mapOf("solo" to .90f, "1girl" to .86f, "1boy" to .84f,
        "furry_male" to .70f, "furry_female" to .78f))
    assertTrue("solo" in ids)
    assertEquals(1, ids.count { it == "1girl" || it == "1boy" })
    assertFalse("1girl" in ids && "1boy" in ids)
}

// 3) 人数不足时物种数上限 = 人数
@Test fun speciesCountNeverExceedsCharacterCount() {
    val ids = labels(mapOf("solo" to .90f, "wolf" to .80f, "fox" to .78f, "cat" to .72f))
    assertTrue(ids.count { it in setOf("wolf", "fox", "cat") } <= 1)
}

// 4) no_humans 清除所有人物/性别/物种
@Test fun noHumansClearsAllSubjectTags() { ... }

// 5) duo 两人：各性别计数与人数一致；两人同物种允许但只出一个物种标签
@Test fun duoRespectsGenderCompositionAndDeduplicatesSpecies() {
    val ids = labels(mapOf("e621_duo" to .90f, "1boy" to .88f, "1girl" to .86f,
        "wolf" to .85f, "fox" to .80f))
    assertTrue("e621_duo" in ids && "1boy" in ids && "1girl" in ids)
    assertTrue(ids.count { it in setOf("wolf", "fox") } <= 2)
}

// 6) 跨帧投票：单帧 solo、单帧 duo 的混合视频不应输出 duo
@Test fun videoVotesSubjectsAcrossFramesNotUnion() { ... }

// 7) multiple 未知总数：男女都强时受 0.50/0.65 约束，不被 total=null 跳过校验
@Test fun unknownTotalStillAppliesUpperBounds() { ... }

// 8) human 与 furry 不同槽位共存；同槽位互斥
@Test fun humanAndFurryAreMutuallyExclusivePerSlot() { ... }
```

---

## 5. 改造三：视频 / 动图按 fps=1 抽帧

### 5.1 目标

- 抽帧节奏与**时间**绑定：默认 **1 帧/秒**，而不是"整段只抽 5/6/8 帧"。
- 保留已有去重/平帧跳过/场景探测/峰值复核/长视频 checkpoint 能力。
- 控制成本：对超长视频设**帧数上限**与**降采样**，避免 1 小时视频抽 3600 帧。

### 5.2 新的抽帧策略

常量（`TaggingOptions.kt` 或新 `VideoSampling.kt`）：

```kotlin
object VideoSampling {
    const val FPS = 1.0                    // 目标 1 fps
    const val MIN_FRAMES = 3               // 极短视频保底（覆盖起/中/尾）
    const val MAX_FRAMES = 240             // 单视频帧数上限（≈4 分钟满帧；更长按比例降采样）
    const val LONG_VIDEO_MS = 300_000L     // 复用 VideoCheckpoint.LONG_VIDEO_MS
    /** 超过 MAX_FRAMES 时：按 duration/(MAX_FRAMES-1) 的步长均匀采，保证首尾 */
}
```

采样时间（替换 `sampleTimesUs(durationMs, frameCount)` 的调用，新增 `sampleTimesUsAtFps`）：

```kotlin
fun videoFrameTimesUs(durationMs: Long): List<Long> {
    if (durationMs <= 0) return listOf(0L)
    val durationUs = durationMs * 1000L
    val want = ceil(durationMs / 1000.0 * FPS).toInt()      // 每秒 1 帧
    val n = want.coerceIn(MIN_FRAMES, MAX_FRAMES)
    // 以 1s 为步长落在 0,1s,2s...；若被 MAX_FRAMES 截断或 MIN_FRAMES 抬高，
    // 则退化为在 [0, duration-1] 上均匀 n 点（保证首尾与均匀性）
    if (want in MIN_FRAMES..MAX_FRAMES) {
        return (0 until n).map { (it * 1_000_000L).coerceAtMost(durationUs - 1) }.distinct()
    }
    val last = durationUs - 1
    return (0 until n).map { (it.toDouble() / (n - 1) * last).toLong() }.distinct()
}
```

行为表：

| 视频时长 | 旧 FAST 档帧数 | 新帧数（1 fps） | 说明 |
|---|---:|---:|---|
| 2 s | 5 | 3 | 低于 MIN_FRAMES，按 3 帧均匀铺开 |
| 10 s | 5 | 10 | 0,1,…,9 s |
| 30 s | 6 | 30 | |
| 90 s | 6（边界 90s 走 else 8） | 90 | |
| 4 min | 8 | 240 | 到 MAX_FRAMES 上限 |
| 30 min | 8 | 240 | 按 240 帧均匀覆盖全程（步长 7.5 s） |
| 2 h | 8 | 240 | 同上，并保留长视频 scene 探针（见下） |

> 如果真机发热/耗时不可接受，把 `FPS` 做成设置项（1.0 默认，0.5 / 2.0 可选）或按 `PerformanceTier` 降档：LOW=0.5fps、MID=1fps、HIGH=1fps；本方案默认 1 fps 对齐需求。

### 5.3 各调用点改造

| 位置 | 现状 | 改法 |
|---|---|---|
| `TaggingOptions.videoFrameCount` | `if (videoKeyframes) 8 else 12` | 废弃帧数语义。改为 `videoSamplingFps: Float = 1f`；`videoKeyframes` 保留为"是否启用场景补充"开关 |
| `TaggingOptions.videoFrameBudget` | 5/6/8 分档 | 删除或改为 `framesPerSecond()` 返回 1.0f；保留 `shortVideoSupplementalTimesUs` 用于短/证据不足视频补测 |
| `AutoTagger.tagVideoFromRetriever` L1637-1647 | `frameBudget = options.videoFrameBudget(durationMs)`；`uniform = sampleTimesUs(durationMs, frameBudget)` | `val uniform = videoFrameTimesUs(durationMs)`；`reducedFastPlan` 判定改为 `uniform.size > MAX_FRAMES`（被截断）或时长档位 |
| `AutoTagger.sampleTimesUs` L1946 | 均匀 N 帧 | 保留做 fallback/测试；新增 `videoFrameTimesUs` 为主 |
| GIF `tagAnimatedGif` L1182-1183 | 同用 `videoFrameCount` | 改用 `videoFrameTimesUs(durationMs)`；GIF 通常 <30 s，1 fps 最多 30 帧，必要时 GIF 单独 cap 60 |
| `videoSamplePlan` L1917-1944 | 长视频额外场景探针；探针数 = `(uniform.size-1)*3+1` | 1 fps 后 240 帧会产生 718 个探针，需**重写预算**：只在 `duration >= LONG_VIDEO_MS` 时对 1s 帧序列做低分辨率签名差（MAD），选变化最大的 `min(16, uniform.size/4)` 个额外时间点；不再复制 3 倍探针 |
| 峰值复核 `detailProbesMs` | 按 `sampled.size*3` 偏移 | 改为基于 1s 步长（`offset = 500_000us` 或 `min(1s, duration/…)`），在峰值前后 ±1 帧处复核 |
| `VideoCheckpoint` | `planId` 固定 `"routed-13"`；segmented 每 3 帧存盘 | 升 `routed-14`（含 `fps`）；`SEGMENT_FRAMES` 在 1 fps 下可保持 3（每 3 秒存一次）或提升到 10 减少 I/O；旧 checkpoint 因 planId 不匹配自动失效（可接受） |
| 进度/耗时 | 按帧数线性 | 阶段文案 `读取视频关键帧 i/N` 自动适配；进度用 `index/frameTimes.size` 已有 |

### 5.4 时序聚合改为"槽位投票"

现状（`AutoTagger.kt:1349-1357`, `1834-1842`）：

```kotlin
val dominant = FrameEvidence.dominantCount(countSamples, durationMs)
val supported = tagScores.filter { id == dominant || hits >= minHits || confidence >= 0.65f }
val modelMatches = FrameEvidence.resolve(supported, dominant)
```

1 fps 后每帧等权（1 秒），改为：

1. **每帧先跑 Stage A–C** 得到 `SubjectResolution`（至少 `totalVote`, `genderVotes`, `speciesVotes`）。
2. **总人数**：按帧投票，取出现时间覆盖最大者；若 no_humans 覆盖 ≥ 60% 则整段 no_humans；`solo` 与 `duo` 接近（差值 < 15% 且都 < 50% 覆盖）→ 取更保守的 `multiple` 或留空，不确认。
3. **性别/物种**：对每个槽位按帧投票；`1girl` 需要 > 50% 帧支持，或不低于最强竞争标签；`wolf` 需要为所有物种投票中的 top-1 且 ≥ 0.5 时长覆盖；`framesSeen < 4` 时退回单帧口径（阈值 0.65 直接确认）。
4. **兜底保留**：现有的 `confidence >= 0.65` 单帧强证据可通过（但若与多数帧冲突，仍需 `contested` 标记）；`detailProbesMs` 补测保留。
5. **输出**：由多数槽位反推标签 + 时间戳（`timedTags` 已存在）；边界/冲突标 `ratingReview` 或新 `subjectReview`。

> 保留 `dominantCount` 作为人数投票函数，不改签名，便于现有测试继续过；新增帧级投票入口。

### 5.5 成本与验收

- 桌面 CPU 4 线程基准：hotfix.14 单图约 0.85 s（安装文档）；1 fps 对 60 s 视频 = 60 帧 ≈ 51 s/视频（桌面），手机端会更慢。因此：
  - **必须保留 `MAX_FRAMES=240` 上限**；对 ≥4 分钟视频按 240 帧均匀覆盖；
  - 平帧/近似帧跳过（`shouldSkipVideoFrame`、`seenSignatures`）保持——动画视频多数帧相邻近似，实际推理帧数通常远小于采样数；
  - 可用 `PerformanceTier`：LOW 档降到 0.5 fps（或保持 1 fps 但更激进跳近似帧），HIGH 保持 1 fps + 场景补充。
  - 验证：抽样 10 个视频（3s/10s/60s/5min/30min）记录实际推理帧数、耗时、温升。

- 新增 `VideoSamplingTest`：
  - `2s → 3 帧`、`10s → 10 帧`、`60s → 60 帧`、`240s → 240 帧`、`300s → 240 帧（均匀覆盖首尾）`、`duration=1ms → 1 帧`。
  - 时间戳严格递增、唯一、`< durationUs`、相邻间隔 ≈1s（未截断时）。
  - `15s/90s` 边界与旧 `videoFrameBudget` 的结果差异记录。
  - GIF 走同一策略。

---

## 6. 其他可一并参考的 e621 做法（按优先级）

| 优先级 | 项 | 做法 | 落点 |
|---|---|---|---|
| P1 | **标签别名 alias** | 建 `tag_aliases.json`（如 `兽耳娘 → animal_ears` 之外的规范词、复数/拼写变体）；打分前归一化。项目已有 `tag_renames_v121.json`，可扩展成 alias 表并在 UI 搜索复用 | `assets` + `TagCatalog.search/mapScoresDetailed` |
| P1 | **轻量 implication** | 仅用于显示与层级去重：`wolf → canid → mammal`、`fox → canid`、`car → vehicle`。**被隐含出的标签不计入 `automaticTagLimit`**（对齐 e621 的 non-implied 规则）；不用于绕过阈值 | `SpeciesTaxonomy` + 标签输出前 |
| P1 | **负向约束 / 矛盾对** | 把 e621 "weird 标签不应同时出现"的常识固化成规则：`no_humans ↔ 人物计数`、`human ↔ furry`、`solo ↔ duo/trio/multiple`、`1girl ↔ 1boy`（单人时）、`wolf ↔ fox`（单槽位） | `SubjectResolver` Stage D |
| P1 | **per-category 阈值 + 类内 top-K** | general 0.35 / copyright 0.60 / character 0.78 / species 0.55；character 类别同时最多保留 `N_character` 个（按人数） | `TagCatalog.mapScoresDetailed` |
| P2 | **自动 meta 标签** | 由文件元数据生成：`animated_gif`（已有）、`short_playtime`(<30s)/`long_playtime`(≥30s)、`sound`/`no_sound`（MediaMetadataRetriever/音轨）、宽高比（`16:9`/`1:1`）、`animated_png`；不交给模型 | `AutoTagger` 后处理，`taxonomy.json` 补条目 |
| P2 | **共现先验抑制幻觉** | 借鉴 JTP 的 `max(target, 1-prior)` 思路：统计词表共现，若某标签在训练语料中几乎只与另一标签同时出现（如 `english_text` 与数字），单标签证据不足时降权/要求共现 | 需要统计脚本，离线做先验表 |
| P2 | **人工审核闭环** | 沿用 e621 的"社区纠错 + 批量更新"：把 borderline、`contested` 标签放进"待复核"；支持 `重新打标所选`（已有）、类别锁定/覆盖（`thresholdOverrides` 已有） | 现有 UI + 日志 |
| P2 | **TWYS 一致性** | 单图内以可见证据为准，不因文件名/外部设定改写性别物种（`filenameHints` 只给非主体标签加分；主体标签禁用 filename 注入） | `AutoTagger.filenameHints` 过滤 |
| P3 | **标签命名规则** | 小写、下划线、禁特殊字符；新标签生成前做规范化校验（已有 taxonomy 用 id，补导出/导入校验） | `TagCatalog` |
| P3 | **评估指标** | 按类别报告 Macro/Micro F1（general/character/species/copyright），增加"主体一致性"指标：单图多性别率、单图多物种率、人数一致率、`no_humans` 误报率 | 离线 200 张审计脚本（hotfix.14 已有一套） |

---

## 7. 实施顺序、风险与验收

### 7.1 建议顺序

| 阶段 | 内容 | 预计改动 |
|---|---|---|
| **P0-1** | taxonomy 补 `tag_category`（0/3/4/5）+ `TagRule.tagCategory` + 类别筛选/展示/阈值 | `TagCatalog.kt`, `taxonomy.json`, `TagComponents.kt`, `MediaQueryBuilder.kt` |
| **P0-2** | `SubjectResolver`（Stage A/B/C/D）+ 替换 `FrameEvidence.resolve` 调用 + 新增 8 个回归用例 | `SubjectPolicy.kt`, `FrameEvidence.kt`, `TagCatalog.kt` |
| **P0-3** | 视频/GIF 抽帧改 `videoFrameTimesUs`（1 fps + 上限）+ 帧级槽位投票 + checkpoint 版本 | `TaggingOptions.kt`, `AutoTagger.kt`, `VideoCheckpoint.kt` |
| **P1** | alias/implication 表、负向约束表、per-category top-K、meta 标签（时长/音频） | 新 assets + `AutoTagger` 后处理 |
| **P2** | 共现先验、主体一致性指标审计、UI 待复核流 | 脚本 + UI |

### 7.2 风险与注意

1. **模型能力边界**：全局多标签 sigmoid 本质上是"图级标签分类"，不是"逐角色属性识别"。`total ≥ 2` 时没有检测框就不可能可靠地把"wolf"配给"哪个性别"——本方案明确：无检测时只保证"数量上限 + 去重"，不强行绑定。要真正按角色绑定，需要接人物/头部检测（可复用 `C4AnimeFace` 的 box 或 `extractDetailCrops`）做逐框分类，列为 P1。
2. **不要破坏 hotfix.14 已验证的收益**：`e621_*` 清零、`ambiguous_gender` 清零、平均标签数 16.3 是回归基线；新逻辑应让"平均标签数不升、冲突再降"。
3. **1 fps 成本**：长视频推理耗时大幅上升，必须带上限、跳帧与档位；先离线复刻测 10 个视频再上真机。
4. **旧库不自动重算**：新流程只影响新打标；旧标签需引导"重新打标所选"（沿用 hotfix.14 安装文档验收第 1 条）。
5. **taxonomy 变更**：新增字段必须默认回退到 `tag_type` 推导，避免旧包/旧词表崩溃；`MediaQueryBuilder` 的类别过滤要兼容无 `tag_category` 的旧库。
6. **阈值回归**：类别默认阈值（尤其 species 0.55 / copyright 0.60）需要用人工标注 200 张做扫参，不要拍脑袋上线。

### 7.3 验收清单

- [ ] `taxonomy.json` 每条都有 `tag_category ∈ {0,3,4,5}`，分布 `8578/48/2828/1185`，单测断言通过。
- [ ] 搜索支持 `cat:0/3/4/5`；标签 chip 按类别着色；导出带 `general:/copyright:/character:/species:` 前缀。
- [ ] 单人图（≥50 张人工集）：`1boy`+`1girl` 共存 = 0；主物种 >1 个 = 0；`solo` 且出现 >1 物种 = 0。
- [ ] 双人图：性别计数之和 ≤ 2；不同物种数 ≤ 2；`duo` 与 `solo` 不共存。
- [ ] `no_humans` 图：人物/性别/物种标签 = 0。
- [ ] 视频：`10s → 10 帧`、`60s → 60 帧`、`>4min → 240 帧`；时间戳单测通过；`VideoCheckpoint` 分段恢复后结果一致。
- [ ] 现有 `testDebugUnitTest` 508 例 + 新增 ~20 例全绿。
- [ ] 离线 200 张审计：平均标签数 ≤ 16.3、`e621_*` = 0、`ambiguous_gender` = 0 且单人冲突率下降到 0；记录耗时变化。

---

## 8. 附：关键代码位置速查

| 主题 | 位置 |
|---|---|
| 标签定义/映射 | `app/src/main/java/com/pictag/app/data/TagCatalog.kt`（`TagRule` L6-23，`mapScoresDetailed` L134-264） |
| 主体策略 | `app/src/main/java/com/pictag/app/data/tagging/SubjectPolicy.kt`（`confirmed` L89，`accepts` L91-102，`jtpScore` L104-112） |
| 人数/性别互斥 | `app/src/main/java/com/pictag/app/data/FrameEvidence.kt`（`resolve` L34-74，`dominantCount` L76-87，`scenePlan` L90-98） |
| 视频帧数配置 | `app/src/main/java/com/pictag/app/data/TaggingOptions.kt`（L149-158） |
| 均匀抽帧 | `app/src/main/java/com/pictag/app/data/AutoTagger.kt`（`sampleTimesUs` L1946-1952） |
| 视频主流程 | `AutoTagger.kt`（`tagVideoFromRetriever` L1620-1889 区域，抽帧计划 L1637-1647，聚合 L1834-1866） |
| 动图流程 | `AutoTagger.kt`（L1180-1388，`sampleCount` L1182） |
| 长视频分段 | `app/src/main/java/com/pictag/app/data/VideoCheckpoint.kt`（`LONG_VIDEO_MS=300_000`、`SEGMENT_FRAMES=3` L86-87） |
| 现有回归测试 | `app/src/test/java/com/pictag/app/SubjectPolicyTest.kt`（L65-102 主体相关） |
| 标签资产 | `app/src/main/assets/taxonomy.json`（12,639 条） |

---

*文档结束。落地时建议按 P0-1 → P0-2 → P0-3 顺序分批提交，每批保持 `testDebugUnitTest` 全绿并保留 hotfix.14 的 200 张离线审计基线做对比。*
