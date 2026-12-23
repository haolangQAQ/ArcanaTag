package com.pictag.app.data

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.text.Normalizer
import java.util.Locale

data class ConceptTerm(
    val label: String,
    val ids: Set<String>,
    val values: Set<String>,
    val children: Set<String> = emptySet(),
    val negative: Boolean = false,
    val prompt: String = label,
)

internal class ConceptDictionary private constructor(
    private val index: Map<String, List<ConceptTerm>>,
    private val friendly: Map<String, String>,
) {
    @Volatile
    var aliases: Map<String, String> = emptyMap()
        private set
    private var readFailed = false

    private fun loadAliases(context: Context) {
        val prefs = context.getSharedPreferences("search_dictionary", Context.MODE_PRIVATE)
        val saved = prefs.getString("aliases", null) ?: return
        try {
            val raw = CryptoManager(context).decryptBytes(Base64.decode(saved, Base64.NO_WRAP))
            val obj = JSONObject(String(raw, Charsets.UTF_8))
            aliases = obj.keys().asSequence().associateWith { obj.getString(it) }
        } catch (_: Exception) {
            readFailed = true
        }
    }

    fun searchTerm(value: String): ConceptTerm? {
        val key = normalize(value)
        val target = aliases[key]
        return if (target == null) term(value) else term(target)
    }

    internal fun editedAliases(alias: String, target: String?): Map<String, String> {
        val key = normalize(alias)
        require(key.isNotBlank() && key !in setOf("-", "not", "排除") && !key.startsWith("-") &&
            "排除" !in key && key.none { it in "\"“”" }) { "请填写有效别名" }
        if (target == null) return aliases - key
        require(key !in index) { "该词已在内置词典中" }
        val candidates = index[normalize(target)].orEmpty()
        val rule = candidates.firstOrNull { it.ids.first() == target.trim() } ?: candidates.singleOrNull()
        requireNotNull(rule) { "请填写唯一的内置标签名或英文 ID" }
        return aliases + (key to rule.ids.first())
    }

    @Synchronized
    fun updateAlias(context: Context, alias: String, target: String?, crypto: CryptoManager = CryptoManager(context)) {
        check(!readFailed) { "本地词典读取失败，已保留原文件" }
        val edited = editedAliases(alias, target)
        val raw = JSONObject(edited).toString().toByteArray(Charsets.UTF_8)
        val payload = Base64.encodeToString(crypto.encryptBytes(raw), Base64.NO_WRAP)
        val saved = context.getSharedPreferences("search_dictionary", Context.MODE_PRIVATE)
            .edit().putString("aliases", payload).commit()
        check(saved) { "保存别名失败" }
        aliases = edited
        revision.value++
    }

    fun exportAliases(): String {
        check(!readFailed) { "本地词典读取失败" }
        return JSONObject().put("version", 1).put("aliases", JSONObject(aliases)).toString(2)
    }

    fun displayName(id: String, original: String): String = friendly[id] ?: original

    fun term(value: String): ConceptTerm? {
        val terms = index[normalize(value)] ?: return null
        return ConceptTerm(
            label = terms.first().label,
            prompt = terms.first().prompt,
            ids = terms.flatMapTo(linkedSetOf()) { it.ids },
            values = terms.flatMapTo(linkedSetOf()) { it.values },
            children = terms.flatMapTo(linkedSetOf()) { it.children },
        )
    }

    fun conceptRows(tags: List<MediaTagEntity>, known: List<MediaConceptRow> = emptyList()): List<MediaConceptRow> {
        val byLabel = known.groupBy { it.displayName }
        return tags.flatMap { tag ->
            val existing = byLabel[tag.tag]
            if (!existing.isNullOrEmpty()) {
                existing.map { row ->
                    if (tag.source == "manual") row.copy(source = "manual", score = 1f) else row
                }
            } else {
                val ids = term(tag.tag)?.ids.orEmpty()
                val id = ids.singleOrNull() ?: "legacy:" + tag.tag
                listOf(MediaConceptRow(tag.mediaId, id, tag.tag, tag.confidence, tag.source))
            }
        }.sortedByDescending { it.source == "manual" }.distinctBy { it.mediaId to it.conceptId }
    }

    /** Semantic alternatives follow only directed subtype links, never related tags. */
    fun prompts(term: ConceptTerm): List<String> {
        val prompts = linkedSetOf(term.prompt)
        val pending = ArrayDeque(term.children)
        val seen = hashSetOf<String>()
        while (pending.isNotEmpty()) {
            val id = pending.removeFirst()
            if (!seen.add(id)) continue
            val child = index[normalize(id)]?.firstOrNull { it.ids.first() == id } ?: continue
            prompts += child.prompt
            pending.addAll(child.children)
        }
        return prompts.toList()
    }

    fun expand(term: ConceptTerm): ConceptTerm {
        if (term.children.isEmpty()) return term
        val ids = term.ids.toMutableSet()
        val values = term.values.toMutableSet()
        val pending = ArrayDeque(term.children)
        val seen = hashSetOf<String>()
        while (pending.isNotEmpty()) {
            val id = pending.removeFirst()
            if (!seen.add(id)) continue
            val child = index[normalize(id)]?.firstOrNull { it.ids.first() == id } ?: continue
            ids.addAll(child.ids)
            values.addAll(child.values)
            pending.addAll(child.children)
        }
        return term.copy(ids = ids, values = values)
    }

    // Accept a segmentation only if the entire phrase is understood. Keep unknown text for free search.
    private fun segment(word: String): List<ConceptTerm>? {
        if (word.length !in 3..48 || word.any { it !in '一'..'鿿' }) return null
        val best = arrayOfNulls<List<ConceptTerm>>(word.length + 1)
        best[word.length] = emptyList()
        for (start in word.lastIndex downTo 0) {
            for (end in minOf(start + 16, word.length) downTo start + 2) {
                val tail = best[end] ?: continue
                val token = searchTerm(word.substring(start, end)) ?: continue
                best[start] = listOf(token) + tail
                break
            }
            if (best[start] == null) for (filler in WEARING) {
                if (!word.startsWith(filler, start)) continue
                val tail = best[start + filler.length] ?: continue
                if (tail.isNotEmpty()) { best[start] = tail; break }
            }
        }
        return best[0]
    }

    fun parse(query: String): List<ConceptTerm> {
        val text = Normalizer.normalize(query, Normalizer.Form.NFKC)
            .replace(Regex("""排除(?=\S)"""), "排除 ")
        val words = TOKEN.findAll(text).map { match ->
            match.groups[1]?.value ?: match.groups[2]?.value ?: match.value
        }.toList()
        val terms = ArrayList<ConceptTerm>()
        var offset = 0
        var negative = false
        while (offset < words.size) {
            val word = words[offset]
            if (word == "-" || word == "排除" || word.equals("not", ignoreCase = true)) {
                negative = true
                offset++
                continue
            }
            val longest = (minOf(words.size, offset + 6) downTo offset + 1).firstNotNullOfOrNull { end ->
                searchTerm(words.subList(offset, end).joinToString(" "))?.let { end to it }
            }
            if (longest != null) {
                terms += longest.second.copy(negative = negative)
                offset = longest.first
            } else {
                val parts = word.split(PARTICLES).filter(String::isNotBlank)
                for (part in parts) {
                    val recognized = searchTerm(part)?.let(::listOf) ?: segment(part)
                    if (recognized != null) terms += recognized.map { it.copy(negative = negative) }
                    else terms += ConceptTerm(normalize(part), emptySet(), emptySet(), negative = negative)
                }
                offset++
            }
            negative = false
        }
        return terms.map { if (it.negative) expand(it) else it }.distinct()
    }

    companion object {
        private val revision = MutableStateFlow(0L)
        val changes = revision.asStateFlow()
        private val TOKEN = Regex("""(?<!\S)-|"([^"]+)"|“([^”]+)”|[^\s]+""")
        private val PARTICLES = Regex("[的和与與、，,]")
        private val WEARING = listOf("穿着", "戴着", "穿著", "戴著", "穿上", "戴上", "佩戴", "穿", "戴")
        private val SPACE = Regex("""\s+""")
        private val empty = ConceptDictionary(emptyMap(), emptyMap())
        private var cached: Pair<TagCatalog, ConceptDictionary>? = null

        fun normalize(value: String): String =
            Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
                .replace('_', ' ').trim().replace(SPACE, " ")

        @Synchronized
        fun load(context: Context, catalog: TagCatalog): ConceptDictionary {
            cached?.takeIf { it.first === catalog }?.let { return it.second }
            val source = try {
                context.assets.open("concept_aliases.json").bufferedReader().use { JSONObject(it.readText()) }
            } catch (_: java.io.FileNotFoundException) {
                return empty
            }
            require(source.getInt("version") == 1)
            val entries = source.getJSONArray("entries")
            val overrides = (0 until entries.length()).associate { i ->
                val item = entries.getJSONObject(i)
                item.getString("id") to item
            }
            val friendly = overrides.mapValues { (_, item) -> item.getString("name") }
            val index = LinkedHashMap<String, MutableList<ConceptTerm>>()
            fun values(json: JSONObject?, key: String): List<String> {
                val arr = json?.optJSONArray(key) ?: return emptyList()
                return (0 until arr.length()).map { arr.getString(it) }
            }
            for (rule in catalog.defs) {
                val item = overrides[rule.id]
                val name = friendly[rule.id] ?: rule.zh
                val legacy = (values(item, "legacy") + ActionRules.legacyIds[rule.id].orEmpty()).distinct()
                val children = values(item, "narrower") + ActionRules.children[rule.id].orEmpty().filter { it in catalog.byId }
                val aliases = (listOf(rule.id, rule.en, rule.zh, name, catalog.labelFor(rule)) + values(item, "aliases") +
                    legacy + legacy.mapNotNull { catalog.byId[it]?.zh }).filter(String::isNotBlank).toSet()
                val term = ConceptTerm(
                    label = name,
                    prompt = item?.optString("prompt")?.takeIf { it.isNotBlank() } ?: rule.en.replace('_', ' ').ifBlank { rule.id },
                    ids = setOf(rule.id) + legacy,
                    values = aliases + aliases.map { it.lowercase(Locale.ROOT) },
                    children = children.toSet(),
                )
                for (alias in aliases.map(::normalize).distinct()) {
                    index.getOrPut(alias) { ArrayList() }.add(term)
                }
            }
            val dictionary = ConceptDictionary(index, friendly)
            dictionary.loadAliases(context)
            cached = catalog to dictionary
            return dictionary
        }
    }
}
