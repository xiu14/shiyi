package party.biatch.shiyi.data.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

internal object Migrations {
    /** 0.3.0：事件支持每年重复（公历 / 农历）与单独的前一天提醒时刻。 */
    val MIGRATION_1_2 = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE events ADD COLUMN repeatRule TEXT NOT NULL DEFAULT 'NONE'")
            db.execSQL("ALTER TABLE events ADD COLUMN lunarMonth INTEGER")
            db.execSQL("ALTER TABLE events ADD COLUMN lunarDay INTEGER")
            db.execSQL("ALTER TABLE events ADD COLUMN lunarLeap INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE events ADD COLUMN remindDayBeforeAt TEXT")
            db.execSQL("ALTER TABLE events ADD COLUMN repeatMonthDay TEXT")
        }
    }

    /** 0.3.1：单个日程可以设成不提醒。 */
    val MIGRATION_2_3 = object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE events ADD COLUMN remindMuted INTEGER NOT NULL DEFAULT 0")
        }
    }

    val ALL = arrayOf(MIGRATION_1_2, MIGRATION_2_3)
}
