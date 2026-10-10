package party.biatch.shiyi.data

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import party.biatch.shiyi.data.db.AppDatabase
import party.biatch.shiyi.data.db.Migrations
import party.biatch.shiyi.domain.EventRepeat
import java.io.File

/**
 * 0.2.0 / 0.3.0 → 当前：按导出的版本 1 schema（schemas/…/1.json）建库并写入数据，再用 App 的 Room 配置打开。
 * Room 打开时执行迁移并按当前实体校验表结构，和手机上覆盖安装后的升级过程一致。
 * （MigrationTestHelper 在 Robolectric 下读不到 test 源集的 assets，所以直接用 schema 文件。）
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MigrationTest {
    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()

    private fun createVersion(file: File, version: Int) {
        val schema = Json.parseToJsonElement(File("schemas/party.biatch.shiyi.data.db.AppDatabase/$version.json").readText())
            .jsonObject.getValue("database").jsonObject
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            for (entity in schema.getValue("entities").jsonArray.map { it.jsonObject }) {
                val table = entity.getValue("tableName").jsonPrimitive.content
                db.execSQL(entity.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                entity["indices"]?.jsonArray?.forEach {
                    db.execSQL(it.jsonObject.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                }
            }
            schema.getValue("setupQueries").jsonArray.forEach { db.execSQL(it.jsonPrimitive.content) }
            db.version = version
            db.execSQL("INSERT INTO memories (id, content, category, createdAt, updatedAt, pinned, active) VALUES (1, '用户10月17日看牙医。', 'EVENT', 1, 1, 0, 1)")
            db.execSQL("INSERT INTO events (id, memoryId, title, location, startAt, zoneId, allDay, remindAtCsv, status) VALUES (7, 1, '牙医复诊', '徐汇', 1792220400000, 'Asia/Shanghai', 0, '1792152000000', 'UPCOMING')")
            db.execSQL("INSERT INTO messages (id, role, content, createdAt, metaJson) VALUES (3, 'USER', '我下周六看牙医', 1, '{}')")
        }
    }

    @Test fun upgradeFrom020KeepsDataAndDefaultsNewColumns() = upgradeFrom(1)

    /** 0.3.0 → 0.3.1：只加 remindMuted。 */
    @Test fun upgradeFrom030KeepsDataAndDefaultsNewColumns() = upgradeFrom(2)

    private fun upgradeFrom(version: Int) = runBlocking {
        val file = context.getDatabasePath("migration-test-$version.db").apply { parentFile?.mkdirs(); delete() }
        createVersion(file, version)
        val db = Room.databaseBuilder(context, AppDatabase::class.java, file.path)
            .addMigrations(*Migrations.ALL).allowMainThreadQueries().build()
        try {
            assertEquals(3, db.openHelper.readableDatabase.version)
            val event = db.eventDao().get(7)!!.toDomain()
            assertEquals("牙医复诊", event.title)
            assertEquals("徐汇", event.location)
            assertEquals(1792220400000, event.startAt)
            assertEquals(listOf(1792152000000), event.remindAt)
            assertEquals(EventRepeat.NONE, event.repeat)
            assertNull(event.lunarMonth)
            assertFalse(event.lunarLeap)
            assertNull(event.remindDayBeforeAt)
            assertNull(event.repeatMonthDay)
            assertFalse(event.remindMuted)
            assertEquals("用户10月17日看牙医。", db.memoryDao().get(1)!!.content)
            assertEquals("我下周六看牙医", db.messageDao().get(3)!!.content)
            // 升级后能正常写入新字段
            db.eventDao().update(db.eventDao().get(7)!!.copy(repeatRule = "LUNAR_YEARLY", lunarMonth = 8, lunarDay = 15))
            assertEquals(EventRepeat.LUNAR_YEARLY, db.eventDao().get(7)!!.toDomain().repeat)
        } finally {
            db.close()
            file.delete()
        }
    }
}
