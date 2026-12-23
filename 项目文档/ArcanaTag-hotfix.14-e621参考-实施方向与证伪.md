# ArcanaTag hotfix.14 参考 e621 改造：适配实施方向与证伪记录

> 目标版本：`ArcanaTag 1.0.0-hotfix.14`（versionCode 160）
> 源码：`D:\PicTagArchive\应用工程\PicTagAndroid`
> 性质：**可落地的实施方向 + 每个方向的证伪过程**。
> 验证方式：在源码副本 `D:\pictag_ascii`（纯英文路径）用本机 JDK 17 + Gradle 8.10.2 离线运行 Robolectric 单元测试；原型改动**只存在于副本**，没有修改正式工程源码。
> 本文所有"实测"均指在该副本上实际编译/运行的结果，不是纸上推演。

---

## 0. 验证环境与总览

### 0.1 测试环境证伪（先证明测试能跑）

| 尝试 | 结果 | 结论 |
|---|---|---|
| 直接在 `D:\PicTagArchive\应用工程\PicTagAndroid` 跑 `gradle testDebugUnitTest` | `ClassNotFoundException: com.pictag.app.SubjectPolicyTest`（测试 worker 找不到测试类） | 中文路径（`应用工程`）在 Gradle test worker 的 classpath 传递中被错误编码，**原路径不能直接跑单测** |
| 把源码复制到纯英文路径 `D:\pictag_ascii`（剔除 1.2 GB `assets/models`）后跑 | `SubjectPolicyTest` 6/6 通过 | **ASCII 副本可以跑**；本文所有验证都在副本完成 |
| 全量基线（副本） | **508 tests，19 failed** | 19 个失败全部是依赖 `assets/models`、tokenizer、AAR 许可清单的测试（测试副本删了模型资产），与主体/分类/视频逻辑无关 |

> 实施建议：CI 或本地跑单测时使用纯英文构建目录（或在 `gradle.properties` 里显式设置 `-Dfile.encoding=UTF-8` 并避免中文路径传递）；正式工程不必移动，但发布验证脚本应在 ASCII 副本执行。

### 0.2 原型改动后的最终结果

| 范围 | 结果 |
|---|---|
| 新增 `E621PrototypeTest`（8 例） | **8/8 通过** |
| 既有 `SubjectPolicyTest`（6 例） | **6/6 通过** |
| 既有 `Hotfix5TaggingSpeedTest`（2 例） | **2/2 通过**（未破坏旧 API） |
| 既有 `AutoTaggerLogicTest`（6 例） | **6/6 通过** |
| 全量（原型改动后） | **516 tests，19 failed**：508→516 只增加 8 个新测试，19 个失败与基线完全相同，**零新增回归** |

### 0.3 方向总表

| 方向 | 首轮假设 | 证伪 | 替换方案 | 替换后验证 |
|---|---|---|---|---|
| D1 类别 0/3/4/5 | 直接按 `tag_type` 映射 | 101 条 species 词条实为计数/性别/部位/动作复合标签，直接映射污染物种类 | 运行时 `TagCategory.resolve(type,id)` + token 级排除 + 白名单 | 分布 `0:8677 / 3:48 / 4:2828 / 5:1086`，测试通过 |
| D2 人数→性别→物种 | 重写为逐角色 slot 三阶段解析 | `mapScoresDetailed` 只有图级分数、无框；多角色无法绑定；`e621_duo` 仅 JTP 产出且默认关闭 | 分层增量守卫：保留计数/性别解析，新增物种基数 + 族去重，早退分支补漏 | 8 例新测 + 6 例既有全过 |
| D3 视频 1 fps | 直接改 `videoFrameBudget` 返回值 | 既有测试断言 5/6/8/12 会失败；`sampleCount*2` 邻帧步长、探针数 `(n-1)*3+1`、checkpoint `count` 校验都受影响 | 新增 `VideoSampling` 纯函数 + 保留旧 API + 改 4 个调用点 + 探针封顶 + planId 升版 | 采样单测通过；接线后编译通过；`AutoTaggerLogicTest`/`Hotfix5` 全过 |
| D4 其他参考项 | 直接照搬 e621 alias/meta | 现有 `tag_renames_v121.json` 是显示重命名表（13661 条），不是语义 alias；taxonomy 无 `short_playtime/sound/no_sound/...` 词条 | alias 表新建；meta 作为 P2 新增词条+元数据提取；per-slot 绑定列为 P1 实验 | 见 §4 |

---

## 1. 方向 D1：标签类别编号 0 / 3 / 4 / 5

### 1.1 现状与映射

`taxonomy.json` 12,639 条，`tag_type` 分布：

| `tag_type` | 数量 | e621 code | 说明 |
|---|---:|---:|---|
| general | 8,578 | **0** | 人数/性别/姿势/动作/场景等 |
| copyright | 48 | **3** | 作品/IP（如 `copyright_pokemon`） |
| character | 2,828 | **4** | 具名角色（如 `hatsune_miku`） |
| species | 1,185 | **5** | 物种/种族（如 `wolf`、`furry`） |

`TagComponents.kt:83-88` 已有 `TagVisualKind { GENERAL, CHARACTER, COPYRIGHT, SPECIES }`，`resolveTagVisualKind()`（L100-125）用 `tagType`/`isCharacter` 分四色——**UI 的四类视觉模型已经存在，缺的是 e621 兼容的数值编号与数据层口径**。

### 1.2 假设 A（被证伪）

> "在 `TagRule` 里加 `tagCategory = mapOf(general→0, copyright→3, character→4, species→5)`，直接由 `tag_type` 映射即可。"

**证伪 1（数据审计，实测）**：`tag_type == "species"` 的 1,185 条里有 **101 条不是物种**：

- 计数标签 5 条：`e621_duo`、`e621_trio`、`e621_group`、`e621_large_group`、`e621_duo_focus`（还有 `e621_group_nudity`）
- 性别/性别×形态复合 36 条：`furry_male`、`furry_female`、`e621_male`、`e621_female`、`e621_female_anthro`、`e621_male/ambiguous`、`e621_gynomorph_anthro`、`e621_clothed_gynomorph` …
- 身体部位 36 条：`wolf_tail`、`dragon_wings`、`cat_ears`、`fur_trim`、`horns`、`leopard_tail` …
- 动作/癖好 20 条：`e621_anthro_fingering_anthro`、`e621_anthro_rimming_anthro`、`e621_athletic_anthro`、`e621_dominant_anthro`、`clothed_pokemon` …
- 其他 4 条：`furry_with_non-furry`、`furry_with_furry`、`e621_ambiguous_feral`、`dragon_print`

如果直接映射：`e621_duo`（双人）会进"物种"类，`wolf_tail`（狼尾）会进"物种"类——这会让用户按"物种 5"筛选时混入计数/身体部位/动作，**类别语义被污染**。故假设 A 不可行。

### 1.3 替换方案 B（已被验证）

**运行时派生 + token 级过滤 + 白名单**，不改 12,639 条 JSON 资产（零迁移风险）：

```kotlin
enum class TagCategory(val code: Int, val e621Name: String, val zh: String) {
    GENERAL(0, "general", "通用"),
    COPYRIGHT(3, "copyright", "作品"),
    CHARACTER(4, "character", "角色"),
    SPECIES(5, "species", "物种");

    companion object {
        fun fromCode(code: Int): TagCategory = entries.firstOrNull { it.code == code } ?: GENERAL
        fun fromLegacy(type: String): TagCategory = when (type) {
            "copyright" -> COPYRIGHT
            "character" -> CHARACTER
            "species" -> SPECIES
            else -> GENERAL
        }

        private val FORM_ONLY = setOf("furry", "e621_anthro", "e621_feral", "e621_humanoid", "taur", "centaur")
        private val FEATURE_SUFFIXES = listOf("_tail", "_wings", "_wing", "_horns", "_horn", "_ears",
            "_paws", "_paw", "_claws", "_claw", "_fur", "_trim", "_print")
        private val NON_SPECIES_PARTS = setOf(
            "male", "female", "ambiguous", "andromorph", "gynomorph", "herm", "intersex",
            "duo", "trio", "group", "focus", "nudity", "clothed", "athletic", "dominant",
        )
        private val NON_SPECIES_WORDS = setOf("fingering", "rimming", "penetration", "macro", "sexual")
        private val SPECIES_WHITELIST = setOf("clothed_pokemon")

        fun isCreatureKind(id: String): Boolean {
            if (id in FORM_ONLY || id in SPECIES_WHITELIST) return true
            val base = id.removePrefix("e621_")
            if (FEATURE_SUFFIXES.any { base.endsWith(it) } ||
                base in setOf("tail", "wings", "horns", "fur_trim")) return false
            if (base.startsWith("furry_with_")) return false
            val tokens = base.split('_', '/')
            return tokens.none { it in NON_SPECIES_PARTS || it in NON_SPECIES_WORDS }
        }

        fun resolve(tagType: String, id: String): TagCategory {
            val legacy = fromLegacy(tagType)
            if (legacy != SPECIES) return legacy
            return if (isCreatureKind(id)) SPECIES else GENERAL
        }
    }
}
```

`TagRule` 末尾加字段（带默认值，旧构造调用无需改）：

```kotlin
val tagCategory: Int = TagCategory.resolve(tagType, id).code,
```

`TagCatalog.fromJson()`（L488-514）优先读可选字段、否则运行时解析：

```kotlin
tagCategory = obj.optInt(
    "tag_category",
    TagCategory.resolve(
        obj.optString("tag_type", defaultType).ifBlank { defaultType },
        obj.getString("id"),
    ).code,
),
```

**再次证伪（关键细节）**：第一版用 `base.contains("macro")` 等子串匹配，结果误伤 **`e621_macropod`（一种袋鼠类物种）** 与 **`clothed_pokemon`**——被改成 0（general）→ 物种条目少 1~2 个。改成 **`base.split('_','/')` token 精确匹配 + 白名单 `clothed_pokemon`** 后修复，并把这两个 id 写成断言锁住。

**实测结果（`E621PrototypeTest.tagCategoryUsesE621Codes` + `countAndCompoundSpeciesTagsDoNotPolluteSpeciesCategory`）**：

```
category distribution = {0=8677, 5=1086, 4=2828, 3=48}
```

- `solo/1girl` → 0，`hatsune_miku` → 4，`copyright_pokemon` → 3，`wolf/furry/e621_macropod/clothed_pokemon` → 5
- `e621_duo/e621_trio/e621_group/furry_male/wolf_tail/e621_anthro_fingering_anthro` → 0
- 总数仍 12,639；4 类分布 `8677+48+2828+1086 = 12639` ✅

### 1.4 具体实施方向（按文件）

| 步骤 | 文件/位置 | 改动 |
|---|---|---|
| 1 | `data/TagCatalog.kt` L6-23 前 | 新增 `enum class TagCategory`；`TagRule` 增 `tagCategory: Int`（默认由 `tagType`+`id` 派生） |
| 2 | `data/TagCatalog.kt` L488-514 `fromJson` | 读取可选 `tag_category`，缺省用 `TagCategory.resolve(...)`；**JSON 资产无需改动** |
| 3 | `ui/TagComponents.kt` L83-88, L100-125 | `TagVisualKind` 与 `TagCategory` 建一一映射（GENERAL↔0、COPYRIGHT↔3、CHARACTER↔4、SPECIES↔5）；`resolveTagVisualKind` 优先用 `rule.tagCategory`，保留旧字符串回退 |
| 4 | `data/MediaQueryBuilder.kt` L10-29 `MediaFilterState` | 增 `categoryCodes: Set<Int> = emptySet()`（可空集合，旧库/旧查询不受影响）；SQL 过滤条件加 `tag_category IN (...)` 或按 `catalog.byId[...]` 内存过滤（现有 selectedTags 已在内存/查询层混用） |
| 5 | 搜索解析（`GallerySearch`/`GalleryViewModel` 的查询词解析） | 识别 `cat:0/3/4/5` 或 `category:general/...` 前缀；4 个 code 直接进 `MediaFilterState.categoryCodes` |
| 6 | 标签导出/导入 | 导出可加 e621 风格前缀 `general:/copyright:/character:/species:`；导入时兼容 |
| 7 | 测试 | 新增 `TagCategoryTest`：分布断言、抽样 id、`e621_macropod/clothed_pokemon` 白名单、旧 JSON 缺字段回退 |

> 建议：`TagRule.tagType` 继续保留（`SubjectPolicy`、`ActionRules`、`MediaRepository:3617`、`SpecialistHeads:92`、`TagComponents:113` 仍在使用），先双轨运行，后续再逐步切到 `tagCategory`。

### 1.5 D1 验收

- `taxonomy.json` 不改也能得到 `{0:8677, 3:48, 4:2828, 5:1086}`；如后续在 JSON 里补 `tag_category`，读取结果一致。
- 搜索 `cat:5` 只返回 `wolf/fox/furry` 等物种；`cat:0` 包含 `solo/1girl/e621_duo/wolf_tail/furry_male`。
- 标签芯片四色与 `TagVisualKind` 一致；旧版无 `tag_category` 的库/包不崩。

---

## 2. 方向 D2：人数 → 每角色性别 → 每角色物种

### 2.1 现有链路（代码事实）

```
mapScoresDetailed (TagCatalog.kt:134-264)
  ├─ SubjectPolicy.Evidence(scores, jtpScores, domain)      // confirmed 门控：furry≥0.50 且 snout/pawpads/body_fur/claws≥0.35
  ├─ 逐词条 独立阈值匹配 (thresholdOverrides / category / 敏感度)
  ├─ applyGenderAndPokemonArbitration()                      // male_only/female_only 互斥、宝可梦 veto
  └─ FrameEvidence.resolve(matched, preferred) (L261)        // 人数/性别计数约束
         ├─ totalIds: no_humans/solo/e621_duo/e621_trio/multiple/e621_group
         ├─ exact: no_humans=0, solo=1, e621_duo=2, e621_trio=3（multiple/group → total=null）
         ├─ 性别: keepMale/keepFemale（non-multiple 用 0.12 边际；multiple 用 0.50 + 0.65×）
         └─ 过滤 count / gender 标签
```

### 2.2 假设 A（被证伪）：直接重写为逐角色 slot 三阶段解析

> "新建 `SubjectSlot` 列表，按 `total` 个槽位，每槽位绑定一个 gender + 一个 species，全部由 `SubjectResolver.resolve()` 输出，替换 `FrameEvidence.resolve()`。"

**证伪 A（三条硬伤，均由代码/数据实测）**：

1. **没有逐角色证据**：`mapScoresDetailed` 的入参只有 `Map<String, Float>`（`scores`、`jtpScores`），不含任何框/坐标；`C4AnimeFace` 只输出 `faceCenterX/Y`、`faceBoxNorm`、`faceCount`（`TaggingResult` L1380-1383），没有"每个角色的类别分数"。模型是图级多标签 sigmoid，**无法把 `wolf` 配给"女子 A"而不是"男子 B"**。强行写槽位绑定只能靠猜。
2. **默认配置下没有精确总数来源**：数据审计显示 `e621_duo / e621_trio / e621_group` 的 `rules` 为空、`jtp_rules` 为 `["duo"]/["trio"]/["group"]`（**只有 JTP 辅助头产出**），而 hotfix.14 默认 `enableFurryJtp=false`。默认链路能用的计数信号只有 WD 的 `solo / multiple / 1girl / 2girls / ...`。三阶段所需的精确"n 人"经常缺失。
3. **回归面过大**：`SubjectPolicyTest` 6 条 + 全量 508 条测试大量依赖现有 `resolve()` 语义（如 `1girl .84 + 1boy .86 + solo .88 → 仅 solo`；`furry .92 + pawpads .60` 保留 `furry + furry_female`）。整段重写风险高、收益不确定。

结论：**"逐角色槽位绑定"的完整三阶段在现有模型/数据下不可行**（要做需先加入检测框 + 逐框推理，见 §4.6）。

### 2.3 替换方案 B（已被验证）：分层增量守卫

保留 Stage A（人数）/ Stage B（性别）现有实现，**新增 Stage C 物种基数约束**，并修复早退绕过：

**新增 `data/tagging/SubjectResolver.kt`（原型已编译通过）**：

```kotlin
internal object SubjectResolver {
    private const val UNKNOWN_MULTI_CAP = 2

    private val FORM_ONLY = setOf("furry", "e621_anthro", "e621_feral", "e621_humanoid", "taur", "centaur")
    private val FEATURE_SUFFIXES = listOf("_tail", "_wings", "_wing", "_horns", "_horn", "_ears",
        "_paws", "_paw", "_claws", "_claw", "_fur", "_trim", "_print")
    private val COMPOUND_PARTS = setOf(
        "male", "female", "ambiguous", "andromorph", "gynomorph", "herm", "intersex",
        "duo", "trio", "group", "focus", "nudity", "clothed", "athletic", "dominant",
    )
    private val COMPOUND_WORDS = setOf("fingering", "rimming", "penetration", "macro", "sexual")
    private val SPECIES_WHITELIST = setOf("clothed_pokemon")

    // 数据审计：taxonomy 没有 canid/felid/mammal/anthro 等祖先词条，族表只能显式维护
    private val familyBySpecies: Map<String, String> = mapOf(
        "wolf" to "canid", "wolf_girl" to "canid", "wolf_boy" to "canid", "werewolf" to "canid",
        "fox" to "canid", "fox_girl" to "canid", "fox_boy" to "canid", "fox_shadow_puppet" to "canid",
        "dog" to "canid", "shiba_inu" to "canid", "coyote" to "canid",
        "cat" to "felid", "black_cat" to "felid", "white_cat" to "felid", "lion" to "felid",
        "tiger" to "felid", "leopard" to "felid", "leopard_girl" to "felid",
        "horse" to "equine", "deer" to "cervid", "cow" to "bovine", "bear" to "ursid",
        "rabbit" to "leporid", "squirrel" to "rodent", "mouse" to "rodent",
        "dragon" to "draconic", "eastern_dragon" to "draconic", "dragon_girl" to "draconic",
        "dragon_boy" to "draconic", "e621_furred_dragon" to "draconic",
        "shark" to "shark", "whale" to "cetacean", "dolphin" to "cetacean",
        "bird" to "avian", "eagle" to "avian", "owl" to "avian", "crow" to "avian",
        "snake" to "reptile", "lizard" to "reptile",
    )

    fun isConcreteSpecies(rule: TagRule): Boolean {
        if (rule.tagType != "species") return false
        if (rule.id in FrameEvidence.totalIds) return false
        if (rule.id in SubjectPolicy.femaleIds || rule.id in SubjectPolicy.maleIds) return false
        if (rule.id in FORM_ONLY) return false
        if (rule.id in SPECIES_WHITELIST) return true
        val base = rule.id.removePrefix("e621_")
        if (base in FORM_ONLY) return false
        if (FEATURE_SUFFIXES.any { base.endsWith(it) } || base in setOf("tail", "wings", "horns", "fur_trim")) return false
        if (base.startsWith("furry_with_")) return false
        val tokens = base.split('_', '/')
        return tokens.none { it in COMPOUND_PARTS || it in COMPOUND_WORDS }
    }

    fun applySpeciesCardinality(matches: List<Pair<TagRule, Float>>, total: Int?): List<Pair<TagRule, Float>> {
        val concrete = matches.filter { isConcreteSpecies(it.first) }
        if (concrete.isEmpty()) return matches
        val limit = when (total) { 0 -> 0; 1 -> 1; 2 -> 2; 3 -> 3; else -> UNKNOWN_MULTI_CAP }
        val kept = concrete.groupBy { familyBySpecies[it.first.id] ?: it.first.id.removePrefix("e621_") }
            .mapValues { (_, list) -> list.maxByOrNull { it.second }!! }
            .values.sortedByDescending { it.second }
            .take(limit)
            .mapTo(HashSet()) { it.first.id }
        return matches.filter { !isConcreteSpecies(it.first) || it.first.id in kept }
    }
}
```

**接入 `FrameEvidence.resolve()`（`FrameEvidence.kt:34-74`）**：

1. 末尾过滤结果不再直接 return，改为 `return SubjectResolver.applySpeciesCardinality(filtered, total)`；
2. **证伪中发现真实 bug**：L42 `if (counts.isEmpty() && people.isEmpty()) return matches` 会**提前返回并绕过**物种约束——当一张图没有任何人数/性别标签（只有 `wolf/fox/cat`）时，多物种仍会全部保留。修为：
   ```kotlin
   if (counts.isEmpty() && people.isEmpty()) {
       return SubjectResolver.applySpeciesCardinality(matches, null)
   }
   ```
   修复后 `duo` 用例（`e621_duo + 4 个物种`）与 `group` 用例（`e621_group + 4 个物种`）才正确降到 ≤2。

**实测行为（`E621PrototypeTest` 输出）**：

```
solo species result  = [furry, wolf, solo, pawpads]     // 4 个物种只剩 wolf
duo species result   = [e621_duo, wolf, cat]             // 4 → 2（同族 fox 被 wolf 吸收，取次族 cat）
group species result = [e621_group, wolf, cat]           // unknown multi 封顶 2
no_humans result     = [no_humans]                        // 人物/性别/物种全清
gender 0.86/0.85 -> [solo]                                 // 单人图不出现男女共存
gender 0.95/0.60 -> [1girl, solo]
gender 0.60/0.95 -> [1boy, solo]
```

全部 8 例新测 + 6 例既有 `SubjectPolicyTest` 通过。

### 2.4 三阶段规则（按实现顺序，含已验证部分标 ✅）

**Stage A 人数**（沿用现有；补齐规则）

| 规则 | 状态 |
|---|---|
| 总人数标签互斥，取分数最高者为 winner（`FrameEvidence.kt:35-37`） | ✅ 既有 |
| `no_humans` 为 winner 时清除全部人物/性别/物种标签（`L65`） | ✅ 既有 + `noHumansClearsSpeciesAndGender` 已测 |
| `e621_duo` 等仅 JTP 产出：WD 侧用 `solo(1)` 与 `1girl/2girls...` 计数、`multiple` 组合反推 | ⚠️ 需补（默认 JTP off 时没有 duo） |
| 总人数未知（`multiple/group`）时，性别计数保留 hotfix.14 的 0.50/0.65 规则 | ✅ 既有 |
| 人数标签与性别计数：`subsets[tag] ≤ total` | ✅ 既有（`L40`, `L66`） |

**Stage B 性别（每角色最多一个性别）**（现有已实现大部分，保留）

| 规则 | 状态 |
|---|---|
| 每性别最多一个计数标签（`2boys` 与 `multiple_boys` 不同时出现） | ✅ hotfix.14 既有，`L60-68` |
| 单人（total=1）时 `1boy`/`1girl` 只能留一个（边际 0.12；接近时都丢，宁缺） | ✅ 既有 + `soloNeverEmitsBothBinaryGenders` 已测（0.86/0.85→[solo]; 0.95/0.60→[1girl]） |
| `furry_male`/`furry_female` 等复合标签受 `keepMale/keepFemale` 约束，不单独造性别 | ✅ 既有（`SubjectPolicy.femaleIds/maleIds`） |
| `no_humans` 时 `ambiguous_gender` 不输出；PHOTO 域不输出 | ✅ hotfix.14 既有（`SubjectPolicy.allow`） |

**Stage C 物种（每角色最多一个主物种 / 族）**（新增，已实测）

| 规则 | 状态 |
|---|---|
| 只对"具体物种"（`isConcreteSpecies`）计数：排除 `furry/anthro/feral/humanoid/taur` 形态词、性别复合、身体部位、动作、计数 | ✅ 原型 |
| 同族合并：`wolf`/`fox`/`dog`/`werewolf`… 同 `canid` 只留分最高一个；跨族按分数排序 | ✅ 原型 |
| `limit = total`（0/1/2/3）；`multiple/group`/未知 → 2 | ✅ 原型 |
| 其余物种**从 matched 移除**（当前原型是丢弃，未入 borderline；可改进为移入 borderline 供人工复核） | ⚠️ 待补 |
| `furry`、`furry_male`、`furry_female` 等形态/复合标签不被该守卫误删 | ✅ 原型（`FORM_ONLY`/`maleIds/femaleIds` 排除） |

**Stage D 一致性闸门**（原型已覆盖 4 条，其余列为后续）

| 校验 | 状态 |
|---|---|
| `no_humans` ⇒ 人物/性别/物种清零 | ✅ 既有 + 新测 |
| 总人数标签唯一 | ✅ 既有 |
| 单人图不出现男女共存 | ✅ 既有 + 新测 |
| 物种数 ≤ 人数（含 unknown → 2） | ✅ 新增 |
| `human` 与 `furry*` 同槽互斥 | ⚠️ taxonomy 无 `human/humanoid` 独立词条（数据审计），当前无需实现；若未来加入需补 |
| 冲突项入 borderline / 诊断计数 | ⚠️ 待补（`TaggingDiagnostics` 记录 `subject_conflict`） |

### 2.5 具体实施方向（文件清单）

| 文件 | 改动 |
|---|---|
| 新增 `data/tagging/SubjectResolver.kt` | 上面的 `isConcreteSpecies` / `applySpeciesCardinality` / `familyBySpecies` |
| `data/FrameEvidence.kt` L42、L62-73 | 结尾调用 `applySpeciesCardinality(filtered, total)`；早退分支同样调用并传 `null` |
| `data/tagging/SubjectPolicy.kt` | 保留 `confirmed/allow/identityLabel`；可把 `familyBySpecies` 放这里（与物种策略同文件）或独立 `SpeciesTaxonomy.kt` |
| `data/TagCatalog.kt` L261 | 不用改（`resolve` 内部已改）；可选把被丢弃物种放进 `borderline` 以支持 UI 复核 |
| `data/AutoTagger.kt` L1349-1357 / L1834-1866 | 视频/GIF 聚合走同一个 `resolve`，无需改调用；但 `tagScores` 是跨帧 `max`，若要"按帧投票"见 §2.6 可选增强 |
| 测试 | 新增 `E621PrototypeTest` 8 例进 `app/src/test`；另建议加 `totalFromPerGenderCounts` 用例（Stage A 补齐后） |

### 2.6 可选增强（不做也不影响 P0）

- **视频帧级人数投票**：当前 `dominantCount(countSamples, durationMs)`（L76-87）按时间中点覆盖选一个总数；可在 1 fps 下改为"每帧 `resolve` 后的 subject set 投票"，阈值 >50% 帧覆盖。列为 P1，需要新的 `framesSeen` 聚合逻辑与测试，本次不纳入已验证范围。
- **per-slot 绑定（P1 实验）**：用 `C4AnimeFace` 的 box（`faceBoxNorm`/`faceCenterX`）或 `extractDetailCrops` 逐框跑一次分类，把框级结果绑定到槽位。**证伪前置条件**：必须先测单框推理耗时；若设备上单图耗时翻倍以上则不做。

### 2.7 D2 验收

- 单人图（`solo` 或只有 `1girl/1boy`）：具体物种数 ≤ 1；`1boy`+`1girl` 共存 = 0；`no_humans` 时人物/性别/物种 = 0。
- `e621_duo` 场景：物种数 ≤ 2；`e621_group/multiple`：≤ 2（可调常量 `UNKNOWN_MULTI_CAP`）。
- 新测 8 例 + 既有 `SubjectPolicyTest` 6 例 + `AutoTaggerLogicTest` 6 例 + `Hotfix5TaggingSpeedTest` 2 例全绿；全量基线 19 个"缺模型资产"失败不新增。

---

## 3. 方向 D3：视频 / 动图 1 fps 抽帧

### 3.1 现状（行号）

| 位置 | 现状 |
|---|---|
| `TaggingOptions.kt:149-150` | `videoFrameCount = if (videoKeyframes) 8 else 12` |
| `TaggingOptions.kt:153-158` | `videoFrameBudget`: FAST 且 keyframes：`<15s→5`、`<90s→6`、else `8`；否则 8/12 |
| `TaggingOptions.kt:162-169` | `fastVideoSupplementalTimesUs`：最多补 2 个中点探针 |
| `AutoTagger.kt:1946-1952` | `sampleTimesUs(duration, n)`：`i/(n-1)*lastUs` 均匀 N 点 |
| `AutoTagger.kt:1182-1183` | GIF 用同一 `videoFrameCount`；`sampleCount` 还用于 L1309 邻帧步长 `duration/(sampleCount*2)` |
| `AutoTagger.kt:1637-1639` | 视频 `frameBudget`、`reducedFastPlan = frameBudget < videoFrameCount`、`uniform = sampleTimesUs(...)` |
| `AutoTagger.kt:1643` | `planId = "$visualEngineId:routed-13:..."`；`VideoCheckpoint.decode` 用 `planId` + `uniform.size` 作 `count` 校验 |
| `AutoTagger.kt:1927` | 长视频场景探针数 = `(uniform.size-1)*3+1`（8 帧→22 探针；**240 帧→718 探针，不可接受**） |
| `AutoTagger.kt:2142` | 诊断预览用 `sampleTimesUs(durationMs, options.videoFrameCount)` 取中间帧 |

### 3.2 假设 A（被证伪）：直接改 `videoFrameBudget` 返回 1 fps 帧数

**证伪 A**：
1. `Hotfix5TaggingSpeedTest` L11-21 明确断言 `5/6/8/8/8/12/8/8`，改 `videoFrameBudget` 直接红；
2. `videoFrameCount` 的语义被 GIF 邻帧步长 `duration/(sampleCount*2)`（L1309）与 `reducedFastPlan`（L1638）复用，改返回值会连带改变去重/补帧路径；
3. `videoSamplePlan` 探针 = `(uniform.size-1)*3+1`，1 fps 后长视频 240 帧 → 718 次 96px 解码，**成本失控**；
4. `VideoCheckpoint.decode` 要求 `count == uniform.size` 且 `times.size >= count`（L97, L102-103），换采样后旧 checkpoint 必须失效（planId/version 要升）。

### 3.3 替换方案 B（已被验证）：独立采样函数 + 保留旧 API + 改调用点

**新增 `object VideoSampling`（放进 `TaggingOptions.kt`，原型已通过）**：

```kotlin
object VideoSampling {
    const val FPS = 1.0
    const val MIN_FRAMES = 3          // 极短视频保底（起/中/尾）
    const val MAX_FRAMES = 240        // 4 分钟满帧；更长按比例降采样

    fun frameTimesUs(durationMs: Long): List<Long> {
        if (durationMs <= 0L) return listOf(0L)
        val durationUs = durationMs * 1000L
        val last = durationUs - 1L
        val wanted = kotlin.math.ceil(durationMs / 1000.0 * FPS).toInt()
        if (wanted in MIN_FRAMES..MAX_FRAMES) {
            return (0 until wanted).map { (it * 1_000_000L).coerceAtMost(last) }.distinct()
        }
        val n = wanted.coerceIn(MIN_FRAMES, MAX_FRAMES)
        return (0 until n).map { (it.toDouble() / (n - 1) * last).toLong() }.distinct()
    }
}
```

**实测（`E621PrototypeTest.videoSamplingIsOneFramePerSecondWithCaps`）**：

| 时长 | `frameTimesUs().size` | 备注 |
|---|---:|---|
| 2 s | 3 | 低于 MIN_FRAMES，均匀 3 帧，末帧 < 2,000,000 μs |
| 10 s | 10 | `[0, 1s, 2s, …, 9s]`，`t[1]=1_000_000`, `t[9]=9_000_000`，严格递增 |
| 60 s | 60 | 1 fps |
| 240 s | 240 | 1 fps 上限 |
| 300 s | 240 | 超过 240 帧后按 240 帧均匀覆盖（含首尾） |

**接线（原型已改并编译/测试通过）**：

| 调用点 | 改法 |
|---|---|
| `AutoTagger.kt:1182-1183` GIF | `val sampleTimesMs = VideoSampling.frameTimesUs(durationMs).map { (it / 1000).toInt() }.distinct().toMutableList(); val sampleCount = sampleTimesMs.size` |
| `AutoTagger.kt:1637-1639` 视频 | `val uniform = VideoSampling.frameTimesUs(durationMs); val reducedFastPlan = uniform.size <= 6`（短视频才允许补测；长视频 1 fps 已足够密） |
| `AutoTagger.kt:1927` 探针 | `val probeCount = minOf(120, maxOf(8, uniform.size)); for (time in sampleTimesUs(durationMs, probeCount))`（探针封顶 120，不再 718） |
| `AutoTagger.kt:2142` 诊断预览 | `val times = VideoSampling.frameTimesUs(durationMs)` 取中间 |
| `AutoTagger.kt:1643` planId | `routed-13` → `routed-14`（旧 checkpoint 自动失效，可接受） |
| `TaggingOptions.videoFrameCount` / `videoFrameBudget` | **保留作为 deprecated 兼容层**（不改 `Hotfix5TaggingSpeedTest`）；新增 `VideoSampling` 后新路径不再调用它 |
| `FrameEvidence.scenePlan`（L90-98） | 保留默认行为；若需限制额外场景帧，新增可选参数 `maxExtra: Int = Int.MAX_VALUE`，长视频调用传 `16`（本次原型未改，避免动既有 `ManualRuntimeRegressionsTest` L54 的断言） |

**实测**：接线后 `gradle testDebugUnitTest --tests E621PrototypeTest --tests SubjectPolicyTest --tests Hotfix5TaggingSpeedTest --tests AutoTaggerLogicTest` → 22 例全过（8+6+2+6），编译无错误。

**二次证伪（成本/风险）**：
- 1 fps 使 60 s 视频从 8 帧变 60 帧（推理量 ×7.5），靠三重约束控制：`MAX_FRAMES=240`、已有 `shouldSkipVideoFrame`（平帧 + 近似帧跳过，L3391-3400）、`isNearDuplicateFrame`（8×8 亮度签名平均差 < 3.0，L2981-2989）。但**相邻 1 s 的动画帧差异更大，跳过率会低于 8 帧方案**——真机耗时必须实测（列为上线前验收项，不在本轮单测可覆盖范围）。若超预算：可用 `PerformanceTier` 在 LOW 档降至 0.5 fps（改 `FPS` 常量或按档传入）。
- 长视频 checkpoint：`VideoCheckpoint.decode` 以 `count` 校验 `uniform.size`，planId 升 `routed-14` 后旧 checkpoint 返回 null 重新打标，行为安全。

### 3.4 D3 验收

- 单测：2 s→3、10 s→10、60 s→60、240 s→240、300 s→240；相邻间隔 1 s（未截断时）；首帧 0；末帧 < duration；GIF 走同一函数。
- 视频打标：`读取视频关键帧 i/N` 中 N 与 `VideoSampling.frameTimesUs().size` 一致；`sampledMs` 时戳与 `frameTimes` 对应。
- 性能：抽 3 s / 10 s / 60 s / 5 min / 30 min 各 1 条真机实测；记录推理帧数、耗时、温升；60 s 视频若超过现有耗时预算的 3 倍需在设置页暴露降档开关。
- 回归：`Hotfix5TaggingSpeedTest` 旧 API 仍通过；`ManualRuntimeRegressionsTest` 的 `dominantCount/scenePlan` 断言不变。

---

## 4. 方向 D4：其他可参考项的可行性（逐项证伪）

| 项 | 假设 | 证伪证据 | 结论/替换 |
|---|---|---|---|
| **alias 别名表** | 复用 `tag_renames_v121.json` 做 alias | 实测该文件是 **13,661 条显示重命名表**（`"伪娘 · otokonoko": "伪娘"`、`"兽人男性": "男性兽人"`），只用于旧标签名→新中文显示名（`MediaRepository.kt:5065+`），无英文↔英文、无 id 级映射 | **不可复用**；新建 `tag_aliases.json`（`alias_id → canonical_id`），在 `TagCatalog` 加载时合并、`search`/导出时归一化。P1 |
| **implication** | 直接做 `wolf → canid → mammal` 展开 | 数据审计：taxonomy **没有 `canid/felid/mammal/anthro/human/humanoid/feral/scalie`** 这些词条，无法作为可展开标签 | **不可按原计划做**；改为 `SubjectResolver` 内部 `familyBySpecies` 做去重（已验证）+ 仅对 `furry` 等已有形态词做轻量规则。P1 |
| **per-category 阈值** | 新增 4 类默认阈值 | `TagCatalog.mapScoresDetailed` 已有 `thresholdOverrides`、`definition.threshold`、`isCharacter` floor 0.55；只需在 `rawBase` 缺省处按 `tagCategory` 给默认值 | **可行**，改动很小；需用 200 张人工集校准。P1 |
| **meta 标签**（short/long_playtime、sound/no_sound、webm、animated_png） | 扫描 `taxonomy.json` 直接启用 | 实测 taxonomy **只有 `animated_gif`**，无 `short_playtime/long_playtime/sound/no_sound/webm/animated_png/animated`；需新增词条 + 从 `MediaMetadataRetriever` 取 `METADATA_KEY_DURATION` 与音轨、按容器格式判 `webm/mp4` | **可行但需改资产**（12,639→补 ~6 条）与后处理注入；P2，不在本轮单测范围 |
| **共现先验抑制（JTP 式）** | 直接用 | 无现成共现统计/语料在工程内；需要离线统计脚本 + 先验表 | P2，非阻塞 |
| **逐角色槽位绑定** | 按角色分配 species/gender | 无检测框级特征（见 §2.2 证伪 1）；`C4AnimeFace` 只有人脸中心/框 | P1 实验：先测逐框推理耗时，翻倍即放弃 |
| **`cat:` 类别筛选** | 在现有 filter 加字段 | `MediaFilterState`（`MediaQueryBuilder.kt:10-29`）已有 `selectedTags/excludedTags` 等可扩展字段；`TagVisualKind` 已有 4 类 | **可行**；加 `categoryCodes` 字段 + 查询解析。P1 |
| **视频按帧主体投票** | 用 `dominantCount` 扩展 | `dominantCount` 已按时间中点区间覆盖（L76-87）；1 fps 下等权后就是"帧数占比"，扩展成本低 | P1（可选增强） |

---

## 5. 最终实施顺序（按风险从低到高）

| 顺序 | 内容 | 原型状态 | 预计改动 |
|---|---|---|---|
| **Step 1（P0）** | D1：`TagCategory` 枚举 + `TagRule.tagCategory` + `TagCatalog.fromJson` 回退 + 4 类测试 | 已验证（分布 8677/48/2828/1086，8 例测试含 2 例类别断言） | `TagCatalog.kt` 约 +70 行；`TagComponents.kt` 小改 |
| **Step 2（P0）** | D2：`SubjectResolver.kt` + `FrameEvidence.resolve` 两处接入（末尾 + 早退）+ 8 例回归 | 已验证（8 新测 + 6 旧测 + 6 AutoTaggerLogic + 2 Hotfix5 全过） | 新文件 ~120 行；`FrameEvidence.kt` 改 2 处 |
| **Step 3（P0）** | D3：`VideoSampling` + `AutoTagger` 4 处调用 + 探针封顶 + planId `routed-14` | 已验证（单测 + 接线编译 + 相关测试全过） | `TaggingOptions.kt` +25 行；`AutoTagger.kt` 改 5 处 |
| **Step 4（P1）** | `cat:` 搜索过滤、UI 四色按 code、导出前缀、alias 表、per-category 阈值、`borderline` 收录被降级物种 | 未做（设计已定） | `MediaQueryBuilder.kt`、`TagComponents.kt`、新 asset |
| **Step 5（P2）** | meta 标签（playtime/sound/webm/animated_png）、共现先验、逐框绑定实验、真机 1 fps 性能调优 | 未做 | 资产 + 后处理 + 性能测试 |

### 落地前的两个硬约束

1. **单测必须在 ASCII 路径跑**（或修好 Gradle 编码配置）；否则会出现测试 worker `ClassNotFoundException`，与代码无关。
2. **正式工程不要直接复制本次原型文件**——原型在 `D:\pictag_ascii`（测试副本，删了 1.2 GB 模型）。按 §1–§3 的代码片段与文件清单在正式工程中逐项应用，应用后先跑 `SubjectPolicyTest`、`E621PrototypeTest`、`Hotfix5TaggingSpeedTest`、`AutoTaggerLogicTest`，再跑全量并对照 19 个既有失败项。

---

## 6. 证伪记录总表（一页版）

| # | 假设 | 证伪方式 | 结果 | 处置 |
|---|---|---|---|---|
| 1 | 中文路径能跑 Gradle 单测 | 实跑 | ❌ `ClassNotFoundException` | 用 ASCII 副本 |
| 2 | `tag_type` 直映 0/3/4/5 | taxonomy 审计 | ❌ 101 条 species 是复合/计数/部位/动作 | 运行时 `resolve` + token 规则 |
| 3 | 子串匹配排除复合物种 | 抽样数据 | ❌ 误伤 `e621_macropod`、`clothed_pokemon` | token 匹配 + 白名单，测试锁定 |
| 4 | 三阶段逐槽位重写 | 代码审计 | ❌ 无框级特征；`e621_duo` 仅 JTP；回归面大 | 分层增量守卫 |
| 5 | 只加末尾物种约束即可 | 运行 `duo` 测试 | ❌ 早退 L42 绕过 | 修早退分支 |
| 6 | 直接改 `videoFrameBudget` | 读 `Hotfix5TaggingSpeedTest` | ❌ 断言 5/6/8/12 会红；连带 3 处语义 | 新增 `VideoSampling`，旧 API 保留 |
| 7 | 1 fps 后探针沿用 `(n-1)*3+1` | 计算 | ❌ 240 帧→718 探针 | 探针封顶 120 |
| 8 | `tag_renames` 可当 alias | 读文件 | ❌ 显示重命名表，非语义 alias | 新建 alias 表（P1） |
| 9 | 直接加 implication 词条 | 查 taxonomy | ❌ 无 canid/felid/mammal 等词条 | 族表内嵌 `SubjectResolver`，已验证 |
| 10 | meta 标签可直接启用 | 查 taxonomy | ❌ 无 playtime/sound/webm 词条 | P2 新增词条 + 元数据提取 |

---

*附：原型副本位于 `D:\pictag_ascii`（仅供复现，未改正式工程）；测试报告在 `D:\pictag_ascii\app\build\reports\tests\testDebugUnitTest\index.html`。*
