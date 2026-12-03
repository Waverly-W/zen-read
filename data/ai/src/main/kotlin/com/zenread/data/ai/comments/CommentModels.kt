// AI reader comments ("书友圈", docs/ai-comments.md): shared value types.
package com.zenread.data.ai.comments

/** What makes a sentence worth talking about (§4.2). Keys are what the model and assets use. */
enum class HotType(val key: String, val zh: String) {
    TWIST("twist", "反转"),
    HYPE("hype", "燃"),
    TEARS("tears", "泪"),
    FUNNY("funny", "笑"),
    QUOTE("quote", "金句"),
    GRIPE("gripe", "槽点"),
    FORESHADOW("foreshadow", "伏笔"),
    ICONIC("iconic", "名场面"),
    DEBUT("debut", "登场"),
    SHIP("ship", "CP"),
    ANGST("angst", "虐"),
    CREEPY("creepy", "细思极恐"),
    DAILY("daily", "日常"),
    ;

    companion object {
        private val byKey = entries.flatMap { listOf(it.key to it, it.zh to it) }.toMap()

        /** Accepts the English key or the Chinese label; anything else is [DAILY]. */
        fun of(value: String?): HotType = byKey[value?.trim()?.lowercase()] ?: byKey[value?.trim()] ?: DAILY
    }
}

/** A persona's character type (§6.1). */
enum class Archetype(val key: String) {
    DETECTIVE("detective"),
    ROASTER("roaster"),
    LITERARY("literary"),
    SHIPPER("shipper"),
    PROTAGONIST_FAN("protagonist_fan"),
    VILLAIN_FAN("villain_fan"),
    NEWBIE("newbie"),
    VETERAN("veteran"),
    CHEERLEADER("cheerleader"),
    SHARP_TONGUE("sharp_tongue"),
    MEME("meme"),
    CRIER("crier"),
    NUMBERS("numbers"),
    CONTRARIAN("contrarian"),
    LURKER("lurker"),
    ;

    companion object {
        fun of(key: String?): Archetype? = entries.firstOrNull { it.key == key }
    }
}

/** One fake reader account from `assets/personas/<lang>.json` (§6.1). */
data class Persona(
    val id: Int,
    val nick: String,
    val level: Int,
    val avatarSeed: Int,
    val avatarKind: String,
    val archetype: Archetype,
    val tone: String,
    val minLength: Int,
    val maxLength: Int,
    val emoji: Double,
    val typo: Double,
    val catchphrases: List<String>,
    val likes: Set<HotType>,
    val activity: Double,
    val examples: List<String>,
)

/** One sentence of a chapter (§3). Offsets are into [paragraph]'s normalized text. */
data class Sentence(
    /** Position in the chapter, 0-based; only meaningful within one chapter. */
    val sid: Int,
    val paragraph: Int,
    val start: Int,
    val end: Int,
    val text: String,
    /** The paragraph is this one sentence. */
    val standalone: Boolean,
)

/** A paragraph handed to the splitter: normalized text and its CFI (null = not addressable). */
data class Paragraph(val text: String, val cfi: String?)

/** What a comment slot asks the persona to do (§6.4). */
enum class Angle(val zh: String, val en: String) {
    ROAST("吐槽", "roast it"),
    QUESTION_MOTIVE("质疑动机", "question the motive"),
    QUOTE_RESONANCE("摘句共鸣", "quote it and react"),
    MEME("玩梗", "make a joke or meme"),
    PREDICT("预测走向", "guess what comes next (no spoilers, just a guess)"),
    ASK("提问", "ask a question"),
    EXPLAIN("科普设定", "explain a detail or worldbuilding point"),
    SIGH("感慨", "sigh / reflect briefly"),
    EMOTION("纯情绪", "pure emotional reaction"),
    FILLER("打卡水评", "throwaway check-in comment"),
}

/** One comment to be written (§4.3): where, by whom, how. */
data class CommentSlot(
    val index: Int,
    val sentence: Sentence,
    val persona: Persona,
    val angle: Angle,
    val filler: Boolean,
    val type: HotType = HotType.DAILY,
)
