package party.biatch.shiyi.data

import androidx.room.Room
import org.robolectric.RuntimeEnvironment
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import party.biatch.shiyi.data.db.AppDatabase
import party.biatch.shiyi.data.db.EventEntity
import party.biatch.shiyi.data.db.MemoryEntity
import party.biatch.shiyi.domain.EventRepeat
import party.biatch.shiyi.domain.EventStatus

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CarryOverEventsTest {
    private val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java)
        .allowMainThreadQueries().build()
    private val store = RoomMemoryStore(db)
    private val now = 1_800_000_000_000L

    @After fun close() = db.close()

    private suspend fun memory(active: Boolean = true, supersededBy: Long? = null) =
        db.memoryDao().insert(MemoryEntity(content = "记忆", category = "RELATION", createdAt = 0, updatedAt = 0,
            active = active, supersededBy = supersededBy))

    private suspend fun supersede(oldId: Long, newId: Long) {
        val old = db.memoryDao().get(oldId)!!
        db.memoryDao().update(old.copy(active = false, supersededBy = newId))
    }

    private suspend fun event(memoryId: Long, startAt: Long = now + 86_400_000, repeat: EventRepeat = EventRepeat.YEARLY,
        status: String = "UPCOMING") = db.eventDao().insert(EventEntity(memoryId = memoryId, title = "妈妈生日",
            location = null, startAt = startAt, zoneId = "Asia/Shanghai", allDay = true, remindAtCsv = "",
            status = status, repeatRule = repeat.name, remindMuted = true))

    @Test fun copiesEventsAlongSupersedeChainToActiveHeadOnce() = runTest {
        // A → B → C：A 有日程，B、C 更新时都没带时间
        val a = memory(); val b = memory(); val c = memory()
        event(a)
        event(a, startAt = now - 1, repeat = EventRepeat.NONE) // 已过去的一次性事件不补
        event(a, status = "DONE")
        supersede(a, b); supersede(b, c)

        assertEquals(1, store.carryOverSupersededEvents(now))
        val copied = store.eventsOf(c).single()
        assertEquals("妈妈生日", copied.title)
        assertTrue(copied.remindMuted)
        assertEquals(EventRepeat.YEARLY, copied.repeat)
        assertEquals(listOf(copied), store.activeUpcomingEvents())
        // 再跑一次不会重复补
        assertEquals(0, store.carryOverSupersededEvents(now))
        assertEquals(3, store.eventsOf(a).size)
    }

    @Test fun prefersNewestPredecessorAndSkipsHeadsWithEventsOrDeleted() = runTest {
        // A → B → C：A、B 都有日程，只补最近的 B
        val a = memory(); val b = memory(); val c = memory()
        event(a, startAt = now + 1)
        val fromB = event(b, startAt = now + 2)
        supersede(a, b); supersede(b, c)
        // D → E：E 更新时带了新日程，不补
        val d = memory(); val e = memory()
        event(d); event(e, startAt = now + 3)
        supersede(d, e)
        // F → G：G 后来被删除，不补
        val f = memory(); val g = memory(active = false)
        event(f)
        supersede(f, g)

        assertEquals(1, store.carryOverSupersededEvents(now))
        assertEquals(now + 2, store.eventsOf(c).single().startAt)
        assertTrue(fromB != store.eventsOf(c).single().id)
        assertEquals(1, store.eventsOf(e).size)
        assertTrue(store.eventsOf(g).isEmpty())
    }

    @Test fun allDayEventStaysVisibleTodayAndDeletedEventIsOnlyMarked() = runTest {
        val a = memory()
        val today = event(a, startAt = now - 3_600_000)
        val yesterday = event(a, startAt = now - 86_400_000)
        val timed = db.eventDao().insert(db.eventDao().get(today)!!.copy(id = 0, allDay = false))
        assertEquals(listOf(today), store.observeUpcomingEvents(now).first().map { it.id })
        store.deleteEvent(today)
        assertTrue(store.observeUpcomingEvents(now).first().isEmpty())
        assertEquals(EventStatus.CANCELLED, store.getEvent(today)!!.status)
        assertEquals(listOf(yesterday, timed), store.activeUpcomingEvents().map { it.id }.sorted())
    }
}
