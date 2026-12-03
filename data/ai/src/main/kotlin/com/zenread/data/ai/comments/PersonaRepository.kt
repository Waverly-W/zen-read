package com.zenread.data.ai.comments

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** A persona as the settings page and the generator see it: built in or the reader's own, with the reader's changes. */
data class PersonaInfo(
    val persona: Persona,
    /** Pool it belongs to: [PersonaCatalog.ZH] or [PersonaCatalog.EN] books. */
    val language: String,
    /** Added by the reader (§6.5); otherwise from `assets/personas`. */
    val custom: Boolean,
    /** A built-in persona the reader changed, disabled or pinned; it can be restored. */
    val modified: Boolean = false,
    val enabled: Boolean = true,
    /** In the circle of every book of its language, as a regular. */
    val pinned: Boolean = false,
)

/** Merges the shipped pools with the reader's rows. Pure. */
object PersonaCatalog {
    const val ZH = "zh"
    const val EN = "en"
    val LANGUAGES = listOf(ZH, EN)

    /** Ids of the reader's personas start here, far above the shipped ones. */
    const val CUSTOM_IDS = 1 shl 20

    fun merge(builtins: Map<String, List<Persona>>, rows: List<PersonaEntity>): List<PersonaInfo> {
        val live = rows.filter { !it.deleted }.associateBy { it.id }
        val builtinIds = HashSet<Int>()
        val shipped = LANGUAGES.flatMap { language ->
            builtins[language].orEmpty().map { default ->
                builtinIds += default.id
                val row = live[default.id]
                val persona = row?.let { PersonaPool.parseOne(it.data) }?.copy(id = default.id)
                if (row == null || persona == null) {
                    PersonaInfo(default, language, custom = false)
                } else {
                    PersonaInfo(persona, language, custom = false, modified = true, enabled = row.enabled, pinned = row.pinned)
                }
            }
        }
        val custom = live.values.filter { it.id !in builtinIds && it.language in LANGUAGES }.sortedBy { it.id }.mapNotNull { row ->
            PersonaPool.parseOne(row.data)?.copy(id = row.id)?.let {
                PersonaInfo(it, row.language, custom = true, enabled = row.enabled, pinned = row.pinned)
            }
        }
        return custom + shipped
    }
}

/**
 * The reader's personas (§6.5): the shipped pools with their changes, and their own. Changes
 * are rows of `persona` in `ai_comments.db` (user data, synced as `aicommentpersona` records);
 * a deleted or restored persona leaves a tombstone so the deletion reaches other devices.
 */
@Singleton
class PersonaRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val db: CommentsDatabase,
) {
    private val dao get() = db.dao()

    private val builtins: Map<String, List<Persona>> by lazy {
        PersonaCatalog.LANGUAGES.associateWith { language ->
            runCatching {
                context.assets.open("personas/$language.json").bufferedReader().use { PersonaPool.parse(it.readText()) }
            }.getOrDefault(emptyList())
        }
    }

    fun observe(): Flow<List<PersonaInfo>> = dao.observePersonas().map { PersonaCatalog.merge(builtins, it) }

    suspend fun all(): List<PersonaInfo> = PersonaCatalog.merge(builtins, dao.personas())

    /** The shipped version of a built-in persona; null for the reader's own. */
    fun default(id: Int): Persona? = builtins.values.firstNotNullOfOrNull { list -> list.firstOrNull { it.id == id } }

    /** A blank persona of the reader's own, with an id no other persona has. */
    suspend fun draft(language: String): PersonaInfo {
        val taken = dao.personas().mapTo(HashSet()) { it.id }
        var id: Int
        do id = Random.nextInt(PersonaCatalog.CUSTOM_IDS, Int.MAX_VALUE) while (id in taken)
        val persona = Persona(
            id = id,
            nick = "",
            level = 3,
            avatarSeed = Random.nextInt(1, 100_000),
            avatarKind = "color",
            archetype = Archetype.VETERAN,
            tone = "",
            minLength = if (language == PersonaCatalog.EN) 5 else 8,
            maxLength = if (language == PersonaCatalog.EN) 40 else 50,
            emoji = 0.1,
            typo = 0.02,
            catchphrases = emptyList(),
            likes = emptySet(),
            activity = 0.6,
            examples = emptyList(),
        )
        return PersonaInfo(persona, language, custom = true)
    }

    /** Stores [info] as the reader's version. */
    suspend fun save(info: PersonaInfo) {
        val id = info.persona.id
        val default = default(id)
        if (default != null && info.persona == default && info.enabled && !info.pinned) {
            // Back to exactly the shipped version (switched off and on again, say): not a change.
            remove(id)
            return
        }
        val custom = default == null
        dao.upsertPersona(
            PersonaEntity(
                id = id,
                language = info.language,
                data = PersonaPool.encode(info.persona).toString(),
                custom = custom,
                enabled = info.enabled,
                pinned = info.pinned,
                updatedAt = clock(id),
            ),
        )
    }

    suspend fun setEnabled(id: Int, enabled: Boolean) {
        val info = all().firstOrNull { it.persona.id == id } ?: return
        if (info.enabled != enabled) save(info.copy(enabled = enabled))
    }

    /** Built-in: back to the shipped version. The reader's own: gone (its comments stay). */
    suspend fun remove(id: Int) {
        val row = dao.persona(id) ?: return
        if (row.deleted) return
        dao.upsertPersona(row.copy(deleted = true, enabled = true, pinned = false, updatedAt = clock(id)))
    }

    /** Wall time, but always after the row's last change, so a change is never older than the one it replaces. */
    private suspend fun clock(id: Int): Long = maxOf(System.currentTimeMillis(), (dao.persona(id)?.updatedAt ?: 0) + 1)
}
