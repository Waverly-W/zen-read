package com.zenread.data.stats

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.zenread.core.common.ApplicationScope
import com.zenread.core.database.ReadStretchRow
import com.zenread.core.database.ReadingStatsDao
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Clock
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private val Context.paceDataStore: DataStore<Preferences> by preferencesDataStore(name = "reading_pace")

/**
 * Reading pace for the reader's "time left" (docs/reading-aids.md §1.2):
 *
 * - [byteSamples]: stretches measured by [PaceMeter] in book bytes, kept in their own DataStore
 *   file `reading_pace` (newest [MAX_STORED] across all books). Not synced.
 * - [pageSamples]: pages per stretch from reading statistics (§14) of the last [STATS_DAYS] days,
 *   the fallback until byte samples exist.
 */
@Singleton
class ReadingPaceRepository @Inject constructor(
    @ApplicationContext context: Context,
    private val dao: ReadingStatsDao,
    @StatsClock private val clock: Clock,
    @ApplicationScope private val appScope: CoroutineScope,
) {
    private val store = context.paceDataStore

    val byteSamples: Flow<List<PaceSample>> =
        store.data.map { PaceSampleCodec.decode(it[SAMPLES]) }.distinctUntilChanged()

    /**
     * Read (not listened) stretches with their page turns, in start order. Only the needed
     * columns of read stretches are loaded, and statistics flushes that change nothing here
     * (a listening stretch, the same values again) do not emit.
     */
    fun pageSamples(): Flow<List<PaceSample>> {
        val today = Instant.ofEpochMilli(clock.millis()).atZone(clock.zone).toLocalDate().toEpochDay()
        return dao.observeReadStretchesBetween(today - STATS_DAYS, today)
            .distinctUntilChanged()
            .map { rows -> rows.map(::toPaceSample) }
            .flowOn(Dispatchers.Default)
    }

    /**
     * Saves the stretch [id] (replacing an earlier save of the same stretch). Runs in the
     * application scope, so a save from a closing reader still completes.
     */
    fun record(id: String, sample: PaceSample) {
        appScope.launch {
            store.edit { prefs ->
                prefs[SAMPLES] = PaceSampleCodec.upsert(prefs[SAMPLES], id, sample, MAX_STORED)
            }
        }
    }

    private companion object {
        val SAMPLES = stringPreferencesKey("samples")
        const val MAX_STORED = 200
        const val STATS_DAYS = 90L
    }
}

internal fun toPaceSample(row: ReadStretchRow): PaceSample =
    PaceSample(row.bookId, row.pages.toDouble(), row.durationMs, row.endedAt)

/**
 * Stored form of the byte samples: one line per stretch, `id\tbookId\tamount\tdurationMs\tendedAt`.
 * Lines that do not parse are dropped.
 */
internal object PaceSampleCodec {
    fun decode(raw: String?): List<PaceSample> = entries(raw).map { it.second }

    fun upsert(raw: String?, id: String, sample: PaceSample, max: Int): String {
        val cleanId = id.filter { it.isLetterOrDigit() || it == '-' }
        val kept = entries(raw).filter { it.first != cleanId } + (cleanId to sample)
        return kept.sortedBy { it.second.endedAt }.takeLast(max).joinToString("\n") { (key, s) ->
            "$key\t${s.bookId}\t${s.amount}\t${s.durationMs}\t${s.endedAt}"
        }
    }

    private fun entries(raw: String?): List<Pair<String, PaceSample>> =
        raw.orEmpty().lineSequence().mapNotNull { line ->
            val parts = line.split('\t')
            if (parts.size != 5) return@mapNotNull null
            val sample = PaceSample(
                bookId = parts[1].toLongOrNull() ?: return@mapNotNull null,
                amount = parts[2].toDoubleOrNull()?.takeIf { it.isFinite() } ?: return@mapNotNull null,
                durationMs = parts[3].toLongOrNull() ?: return@mapNotNull null,
                endedAt = parts[4].toLongOrNull() ?: return@mapNotNull null,
            )
            parts[0].takeIf { it.isNotEmpty() }?.let { it to sample }
        }.toList()
}
