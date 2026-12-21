package cn.com.dcsgo.mihx.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import cn.com.dcsgo.mihx.data.local.MelodyDatabase
import cn.com.dcsgo.mihx.data.local.dao.MelodyDao
import cn.com.dcsgo.mihx.data.local.entity.ListeningLifetimeEntity
import cn.com.dcsgo.mihx.data.local.entity.PlaybackEventEntity
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * [ListeningFootprintRepository] 的真库（Room in-memory）逻辑测试。
 *
 * 通过注入固定 [nowProvider] 精确验证：
 * - 首次回填：lifetime = 全部 playback_events 之和，当年年度行写入未冻结；
 * - 12/20 23:00 冻结边界：已过结算点的年份只聚合 [年初, 12/20 23:00)，之后不计入年卡片；
 * - lifetime 单调覆盖全部明细（含 12/20 之后那段不进年卡片的时长）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ListeningFootprintRepositoryTest {

    private lateinit var db: MelodyDatabase
    private lateinit var dao: MelodyDao
    private val zone: ZoneId = ZoneId.systemDefault()

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, MelodyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.melodyDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun at(year: Int, month: Int, day: Int, hour: Int): Long =
        LocalDateTime.of(year, month, day, hour, 0).atZone(zone).toInstant().toEpochMilli()

    private suspend fun insertEvent(atMs: Long, durationMs: Long, effective: Boolean = true) {
        dao.insertPlaybackEvent(
            PlaybackEventEntity(
                songId = 1,
                startedAtMs = atMs,
                durationMs = durationMs,
                isEffectivePlay = effective,
            ),
        )
    }

    @Test
    fun firstLoadBackfillsLifetimeAndCurrentYear() = runBlocking {
        insertEvent(at(2026, 3, 1, 10), 3_600_000)
        insertEvent(at(2026, 6, 1, 10), 1_800_000)
        val fixedNow = at(2026, 12, 15, 10)
        val repo = ListeningFootprintRepository(dao) { fixedNow }

        val footprint = repo.loadFootprint(2026)

        assertEquals("lifetime = 全部事件之和", 5_400_000L, footprint.lifetimeTotalMs)
        val y2026 = footprint.yearStats.first { it.year == 2026 }
        assertEquals(5_400_000L, y2026.totalDurationMs)
        assertEquals(2, y2026.effectivePlayCount)
        assertFalse("未到 12/20，当年不应冻结", y2026.frozen)
        assertTrue(
            "逐日明细应含 2026-03-01",
            footprint.yearDaily.any { it.day.toString() == "2026-03-01" },
        )
    }

    @Test
    fun settledYearFreezesAtDec20AndExcludesLaterListening() = runBlocking {
        // 年度区间内：1/5 与 12/19 22:00（均早于 12/20 23:00）。
        insertEvent(at(2026, 1, 5, 12), 1_000_000)
        insertEvent(at(2026, 12, 19, 22), 2_000_000)
        // 12/20 之后（12/25）——不计入 2026 年卡片，但要计入 lifetime。
        insertEvent(at(2026, 12, 25, 10), 4_000_000)

        val fixedNow = at(2027, 1, 10, 10)
        val repo = ListeningFootprintRepository(dao) { fixedNow }
        val footprint = repo.loadFootprint(2027)

        val y2026 = footprint.yearStats.first { it.year == 2026 }
        assertEquals("只聚合到 12/20 23:00，排除 12/25", 3_000_000L, y2026.totalDurationMs)
        assertEquals(2, y2026.effectivePlayCount)
        assertTrue("已过结算点应冻结", y2026.frozen)

        assertEquals("lifetime 覆盖全部明细（含 12/25）", 7_000_000L, footprint.lifetimeTotalMs)
    }

    @Test
    fun ensureUpToDateSettlesWithoutFullLoad() = runBlocking {
        insertEvent(at(2026, 6, 1, 12), 1_000_000)
        val fixedNow = at(2026, 12, 15, 10)
        val repo = ListeningFootprintRepository(dao) { fixedNow }

        repo.ensureUpToDate()

        val y2026 = dao.listeningYearStat(2026)
        assertNotNull(y2026)
        assertEquals(1_000_000L, y2026!!.totalDurationMs)
        assertFalse(y2026.frozenAtMs != null)
    }

    @Test
    fun recordPlaybackSessionTriggersSettlement() = runBlocking {
        // 结算时刻在 2027 年初：此时 2026 已过 12/20，播放结算应自动把 2026 冻结入年表。
        val fixedNow = at(2027, 1, 10, 10)
        val repo = ListeningFootprintRepository(dao) { fixedNow }
        val playStats = PlayStatsRepository(dao, repo)

        playStats.recordPlaybackSession(
            songId = 1,
            startedAtMs = at(2026, 12, 19, 22),
            durationMs = 2_000_000,
            isEffectivePlay = true,
        )

        val y2026 = dao.listeningYearStat(2026)
        assertNotNull("播放结算应触发 2026 年度结算写入", y2026)
        assertTrue("应已冻结", y2026!!.frozenAtMs != null)
        assertEquals(2_000_000L, y2026.totalDurationMs)
    }

    @Test
    fun concurrentSessionsAndSettlementKeepLifetimeEqualToEvents() = runBlocking {
        val fixedNow = at(2026, 6, 15, 12)
        val repo = ListeningFootprintRepository(dao, db) { fixedNow }
        val playStats = PlayStatsRepository(dao, repo, db)
        val sessionCount = 20

        coroutineScope {
            val settlement = async(Dispatchers.IO) { repo.ensureUpToDate() }
            val recordings = (1..sessionCount).map { index ->
                async(Dispatchers.IO) {
                    playStats.recordPlaybackSession(
                        songId = 1,
                        startedAtMs = fixedNow - index,
                        durationMs = 1_000L,
                        isEffectivePlay = true,
                    )
                }
            }
            settlement.await()
            recordings.awaitAll()
        }

        val expectedDuration = sessionCount * 1_000L
        assertEquals(expectedDuration, dao.totalDurationBetween(0L, Long.MAX_VALUE))
        assertEquals(expectedDuration, dao.listeningLifetime()!!.totalDurationMs)
        val currentYear = dao.listeningYearStat(2026)!!
        assertEquals(expectedDuration, currentYear.totalDurationMs)
        assertEquals(sessionCount, currentYear.effectivePlayCount)
    }

    @Test
    fun cancellationDuringSettlementPropagatesAndRollsBackSession() = runBlocking {
        dao.upsertListeningLifetime(ListeningLifetimeEntity(totalDurationMs = 0L))
        val cancellingRepository = object : cn.com.dcsgo.mihx.domain.repository.ListeningFootprintRepository {
            override suspend fun loadFootprint(
                currentYear: Int,
            ): cn.com.dcsgo.mihx.domain.repository.ListeningFootprint = error("not used")

            override suspend fun ensureUpToDate() {
                throw CancellationException("cancel during settlement")
            }
        }
        val playStats = PlayStatsRepository(dao, cancellingRepository, db)
        var cancelled = false

        try {
            playStats.recordPlaybackSession(
                songId = 1,
                startedAtMs = at(2026, 6, 15, 12),
                durationMs = 1_000L,
                isEffectivePlay = true,
            )
        } catch (_: CancellationException) {
            cancelled = true
        }

        assertTrue("取消异常必须传播给调用者", cancelled)
        assertEquals(0L, dao.totalDurationBetween(0L, Long.MAX_VALUE))
        assertEquals(0L, dao.listeningLifetime()!!.totalDurationMs)
    }
}
