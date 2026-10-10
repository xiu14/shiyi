package party.biatch.shiyi.reminder

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import party.biatch.shiyi.ShiyiApp
import party.biatch.shiyi.domain.EventRepeat
import party.biatch.shiyi.domain.EventStatus
import party.biatch.shiyi.domain.MemoryCategory
import party.biatch.shiyi.domain.MemoryEvent
import party.biatch.shiyi.engine.EventInput
import party.biatch.shiyi.engine.EventPlanner
import java.time.Instant
import java.time.ZoneId

/**
 * 真机上验证提醒链路：建一个约 70 秒后开始、「当天提前 1 小时」已过、只剩自定义提醒的日程，
 * 同步后系统闹钟已登记，等闹钟触发后通知栏出现通知。另建一个农历生日核对换算。结束删除测试数据。
 * 需要先授予通知权限：adb shell pm grant party.biatch.shiyi android.permission.POST_NOTIFICATIONS
 */
@RunWith(AndroidJUnit4::class)
class DeviceReminderTest {
    private fun report(message: String) {
        Log.i("ShiyiDeviceTest", message)
        InstrumentationRegistry.getInstrumentation().sendStatus(0, android.os.Bundle().apply { putString("stream", "$message\n") })
    }

    @Test fun alarmFiresAndPostsNotification() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<ShiyiApp>()
        val c = app.container
        assertTrue("没有通知权限", Reminders.canNotify(app))
        val now = c.time.now()
        val memoryId = c.memories.add("测试：拾忆提醒链路", MemoryCategory.EVENT, null, FloatArray(1024) { 0f }.also { it[0] = 1f }, "device-test")
        val birthdayId = c.memories.add("测试：农历生日", MemoryCategory.RELATION, null, FloatArray(1024) { 0f }.also { it[0] = 1f }, "device-test")
        try {
            // 自定义「前一天提醒」到 35 秒后：事件放在明天同一时刻 + 35 秒，提醒 = 今天 now+35s
            val fireAt = now.plusSeconds(35)
            val start = fireAt.plusDays(1)
            val eventId = c.memories.addEvent(MemoryEvent(0, memoryId, "拾忆提醒测试", "真机", start.toInstant().toEpochMilli(),
                now.zone.id, false, emptyList(), EventStatus.UPCOMING,
                remindDayBeforeAt = "%02d:%02d:%02d".format(fireAt.hour, fireAt.minute, fireAt.second)))
            val lunar = EventPlanner.plan(EventInput("测试农历生日", null, "", true, null, repeat = "yearly", lunar = true, lunarMonth = 8, lunarDay = 15), "", now, c.settings.current()).event!!
            val birthdayEvent = c.memories.addEvent(lunar.copy(memoryId = birthdayId))
            c.reminderSync.sync()

            val synced = c.memories.getEvent(eventId)!!
            report("提醒时刻 ${synced.remindAt.map { Instant.ofEpochMilli(it).atZone(now.zone).toLocalTime() }}")
            val at = synced.remindAt.first()
            val pi = PendingIntent.getBroadcast(app, 0, Intent(app, ReminderReceiver::class.java).setData(Uri.parse("shiyi://reminder/$eventId/$at")),
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)
            assertNotNull("系统闹钟没有登记", pi)
            val birthday = c.memories.getEvent(birthdayEvent)!!
            val date = Instant.ofEpochMilli(birthday.startAt).atZone(ZoneId.of(birthday.zoneId)).toLocalDate()
            report("农历八月十五下一次：$date，提醒 ${birthday.remindAt.map { Instant.ofEpochMilli(it).atZone(now.zone) }}")
            assertEquals(EventRepeat.LUNAR_YEARLY, birthday.repeat)
            assertEquals("2027-09-15", date.toString())

            val manager = app.getSystemService(NotificationManager::class.java)
            val deadline = System.currentTimeMillis() + 120_000
            while (System.currentTimeMillis() < deadline && manager.activeNotifications.none { it.id == (eventId % Int.MAX_VALUE).toInt() }) delay(1000)
            val posted = manager.activeNotifications.firstOrNull { it.id == (eventId % Int.MAX_VALUE).toInt() }
            report("通知：${posted?.notification?.extras?.getCharSequence("android.title")} / ${posted?.notification?.extras?.getCharSequence("android.text")}，" +
                "触发延迟 ${(System.currentTimeMillis() - at) / 1000} 秒以内")
            assertNotNull("120 秒内没有收到提醒通知", posted)
            manager.cancel(posted!!.id)
        } finally {
            c.memories.hardDelete(memoryId)
            c.memories.hardDelete(birthdayId)
            c.reminderSync.sync()
        }
    }
}
