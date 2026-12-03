package com.zenread.data.ai.comments

import kotlin.random.Random
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** Parses `assets/personas/<lang>.json` (§6.1). Entries with missing or out-of-range fields are skipped. */
object PersonaPool {
    const val MAX_NICK = 40

    fun parse(json: String): List<Persona> {
        val root = runCatching { Json.parseToJsonElement(json) as? JsonObject }.getOrNull() ?: return emptyList()
        val list = root["personas"] as? JsonArray ?: return emptyList()
        return list.mapNotNull { (it as? JsonObject)?.toPersona() }.distinctBy { it.id }
    }

    /** One entry; null when it is not valid. */
    fun parseOne(json: String): Persona? = runCatching { Json.parseToJsonElement(json) as? JsonObject }.getOrNull()?.toPersona()

    /** The entry format of the asset files, so [parseOne] reads it back unchanged. */
    fun encode(p: Persona): JsonObject = buildJsonObject {
        put("id", p.id)
        put("nick", p.nick)
        put("level", p.level)
        putJsonObject("avatar") {
            put("seed", p.avatarSeed)
            put("kind", p.avatarKind)
        }
        put("archetype", p.archetype.key)
        put("tone", p.tone)
        putJsonArray("len") {
            add(JsonPrimitive(p.minLength))
            add(JsonPrimitive(p.maxLength))
        }
        put("emoji", p.emoji)
        put("typo", p.typo)
        putJsonArray("catchphrases") { p.catchphrases.forEach { add(JsonPrimitive(it)) } }
        putJsonArray("likes") { p.likes.sortedBy { it.ordinal }.forEach { add(JsonPrimitive(it.key)) } }
        put("activity", p.activity)
        putJsonArray("examples") { p.examples.forEach { add(JsonPrimitive(it)) } }
    }

    private fun JsonObject.toPersona(): Persona? {
        val id = int("id") ?: return null
        val nick = string("nick")?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_NICK } ?: return null
        val avatar = this["avatar"] as? JsonObject
        val len = (this["len"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.intOrNull }
        if (len == null || len.size != 2 || len[0] < 1 || len[0] >= len[1]) return null
        return Persona(
            id = id,
            nick = nick,
            level = int("level")?.coerceIn(1, 12) ?: 1,
            avatarSeed = avatar?.int("seed") ?: id,
            avatarKind = avatar?.string("kind") ?: "initial",
            archetype = Archetype.of(string("archetype")) ?: return null,
            tone = string("tone").orEmpty(),
            minLength = len[0],
            maxLength = len[1],
            emoji = double("emoji")?.coerceIn(0.0, 1.0) ?: 0.0,
            typo = double("typo")?.coerceIn(0.0, 1.0) ?: 0.0,
            catchphrases = strings("catchphrases"),
            likes = strings("likes").map(HotType::of).toSet(),
            activity = double("activity")?.coerceIn(0.05, 1.0) ?: 0.5,
            examples = strings("examples"),
        )
    }

    private fun JsonObject.prim(key: String) = this[key] as? JsonPrimitive
    private fun JsonObject.string(key: String) = prim(key)?.takeIf { it.isString }?.contentOrNull
    private fun JsonObject.int(key: String) = prim(key)?.takeUnless { it.isString }?.intOrNull
    private fun JsonObject.double(key: String) = prim(key)?.takeUnless { it.isString }?.doubleOrNull
    private fun JsonObject.strings(key: String) = (this[key] as? JsonArray).orEmpty()
        .mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.trim()?.takeIf(String::isNotEmpty) }
}

/** A persona drawn into one book's circle (§6.2). */
data class CastMember(val persona: Persona, val regular: Boolean, val weight: Double = 1.0, val blocked: Boolean = false)

/** Draws a book's circle of readers. Pure and seeded, so the same book gets the same circle. */
object CastBuilder {
    const val SIZE = 30
    const val REGULARS = 6

    fun build(pool: List<Persona>, random: Random, size: Int = SIZE, regulars: Int = REGULARS): List<CastMember> {
        val chosen = weightedSample(pool, size, random) { it.activity }
        val regularIds = weightedSample(chosen, regulars, random) { it.activity }.map { it.id }.toSet()
        return chosen.map { CastMember(it, regular = it.id in regularIds) }
    }

    /** A book's circle from its stored rows and today's personas; [added] are new rows to store. */
    data class Resolved(val cast: List<CastMember>, val added: List<CastMember>)

    /**
     * The circle of a book in [language] (§6.2, §6.5): the stored members whose persona is still
     * enabled (with its current settings), a fresh draw when nothing is stored, a top-up when the
     * reader disabled more than half of it, and every pinned persona of the language as a regular.
     */
    fun resolve(stored: List<CastEntity>, personas: List<PersonaInfo>, language: String, random: Random): Resolved {
        val enabled = personas.filter { it.enabled }
        val byId = enabled.associateBy { it.persona.id }
        val pool = enabled.filter { it.language == language }.map { it.persona }
        val kept = stored.mapNotNull { row -> byId[row.personaId]?.let { CastMember(it.persona, row.regular, row.weight, row.blocked) } }
        val added = when {
            stored.isEmpty() -> build(pool, random)
            kept.size < SIZE / 2 -> {
                val storedIds = stored.mapTo(HashSet()) { it.personaId }
                build(pool.filter { it.id !in storedIds }, random, size = SIZE - kept.size, regulars = 0)
            }
            else -> emptyList()
        }
        val cast = kept + added
        val inCast = cast.mapTo(HashSet()) { it.persona.id }
        val pinned = enabled.filter { it.pinned && it.language == language && it.persona.id !in inCast }
            .map { CastMember(it.persona, regular = true) }
        return Resolved(cast + pinned, added)
    }

    /** Without replacement (Efraimidis–Spirakis keys). */
    internal fun <T> weightedSample(items: List<T>, n: Int, random: Random, weight: (T) -> Double): List<T> =
        items.map { item ->
            val w = weight(item).coerceAtLeast(1e-6)
            item to Math.pow(random.nextDouble().coerceAtLeast(1e-12), 1.0 / w)
        }.sortedByDescending { it.second }.take(n).map { it.first }
}

/**
 * Assigns a persona and an angle to every comment slot of a chapter (§6.4). Pure.
 *
 * Weight `activity × (1 + 2·likes the type) × (regular ? 2 : 1) × (already in this chapter ? 0.3 : 1) × book weight`;
 * one archetype per sentence; at most [MAX_PER_CHAPTER] distinct personas per chapter.
 */
object PersonaPicker {
    const val MAX_PER_CHAPTER = 12

    data class Demand(val sentence: Sentence, val type: HotType, val count: Int, val filler: Boolean = false)

    fun assign(demands: List<Demand>, cast: List<CastMember>, random: Random): List<CommentSlot> {
        val active = cast.filter { !it.blocked }
        if (active.isEmpty()) return emptyList()
        val used = LinkedHashSet<Int>()
        val slots = mutableListOf<CommentSlot>()
        // Hottest sentences pick first, so they get the best-matched voices.
        for (demand in demands.sortedByDescending { it.count }) {
            val archetypes = mutableSetOf<Archetype>()
            val angles = mutableSetOf<Angle>()
            repeat(demand.count) {
                val candidates = active.filter { member ->
                    member.persona.archetype !in archetypes &&
                        (used.size < MAX_PER_CHAPTER || member.persona.id in used)
                }.ifEmpty { return@repeat }
                val member = pick(candidates, random) { member ->
                    val p = member.persona
                    var w = p.activity * member.weight
                    if (demand.type in p.likes) w *= 3.0
                    if (member.regular) w *= 2.0
                    if (p.id in used) w *= 0.3
                    if (demand.filler && p.archetype in FILLER_ARCHETYPES) w *= 4.0
                    w
                }
                archetypes += member.persona.archetype
                used += member.persona.id
                val angle = if (demand.filler) Angle.FILLER else angleFor(demand.type, member.persona.archetype, angles, random)
                angles += angle
                slots += CommentSlot(0, demand.sentence, member.persona, angle, demand.filler, demand.type)
            }
        }
        return slots.sortedWith(compareBy({ it.sentence.sid }, { it.persona.id }))
            .mapIndexed { i, slot -> slot.copy(index = i + 1) }
    }

    private val FILLER_ARCHETYPES = setOf(Archetype.CHEERLEADER, Archetype.LURKER, Archetype.MEME)

    private val BY_TYPE: Map<HotType, List<Angle>> = mapOf(
        HotType.TWIST to listOf(Angle.EMOTION, Angle.QUESTION_MOTIVE, Angle.PREDICT, Angle.ROAST),
        HotType.HYPE to listOf(Angle.EMOTION, Angle.MEME, Angle.SIGH),
        HotType.TEARS to listOf(Angle.EMOTION, Angle.SIGH, Angle.QUOTE_RESONANCE),
        HotType.FUNNY to listOf(Angle.MEME, Angle.EMOTION, Angle.ROAST),
        HotType.QUOTE to listOf(Angle.QUOTE_RESONANCE, Angle.SIGH, Angle.ROAST),
        HotType.GRIPE to listOf(Angle.ROAST, Angle.QUESTION_MOTIVE, Angle.MEME),
        HotType.FORESHADOW to listOf(Angle.PREDICT, Angle.EXPLAIN, Angle.ASK),
        HotType.ICONIC to listOf(Angle.EMOTION, Angle.MEME, Angle.QUOTE_RESONANCE),
        HotType.DEBUT to listOf(Angle.PREDICT, Angle.ASK, Angle.ROAST),
        HotType.SHIP to listOf(Angle.EMOTION, Angle.MEME, Angle.PREDICT),
        HotType.ANGST to listOf(Angle.EMOTION, Angle.SIGH, Angle.ROAST),
        HotType.CREEPY to listOf(Angle.EXPLAIN, Angle.PREDICT, Angle.EMOTION),
        HotType.DAILY to listOf(Angle.ROAST, Angle.MEME, Angle.SIGH, Angle.ASK),
    )

    private val BY_ARCHETYPE: Map<Archetype, Angle> = mapOf(
        Archetype.DETECTIVE to Angle.EXPLAIN,
        Archetype.ROASTER to Angle.ROAST,
        Archetype.LITERARY to Angle.QUOTE_RESONANCE,
        Archetype.NEWBIE to Angle.ASK,
        Archetype.MEME to Angle.MEME,
        Archetype.CRIER to Angle.EMOTION,
        Archetype.CONTRARIAN to Angle.QUESTION_MOTIVE,
        Archetype.SHARP_TONGUE to Angle.ROAST,
        Archetype.VETERAN to Angle.PREDICT,
    )

    private fun angleFor(type: HotType, archetype: Archetype, taken: Set<Angle>, random: Random): Angle {
        val options = (BY_TYPE[type].orEmpty() + listOfNotNull(BY_ARCHETYPE[archetype])).distinct()
        val fresh = options.filter { it !in taken }.ifEmpty { options }
        // The archetype's own angle wins half the time: a roaster mostly roasts.
        BY_ARCHETYPE[archetype]?.let { if (it in fresh && random.nextBoolean()) return it }
        return fresh[random.nextInt(fresh.size)]
    }

    private fun <T> pick(items: List<T>, random: Random, weight: (T) -> Double): T {
        val weights = items.map { weight(it).coerceAtLeast(0.0) }
        val total = weights.sum()
        if (total <= 0.0) return items[random.nextInt(items.size)]
        var r = random.nextDouble() * total
        items.forEachIndexed { i, item ->
            r -= weights[i]
            if (r <= 0) return item
        }
        return items.last()
    }
}
