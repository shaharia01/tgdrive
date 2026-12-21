package com.tgdrive.app

import android.app.Application
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import com.tgdrive.app.data.AppDb
import com.tgdrive.app.data.Prefs
import com.tgdrive.app.tg.Repository
import com.tgdrive.app.tg.TgBridge
import com.tgdrive.app.work.TransferEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Hand-rolled service locator; the app is small enough not to need a DI framework. */
class AppGraph(val app: Application) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val prefs = Prefs(app)
    val db: AppDb = Room.databaseBuilder(app, AppDb::class.java, "tgdrive.db")
        .fallbackToDestructiveMigration()
        .addCallback(object : RoomDatabase.Callback() {
            // The cache was just wiped, so the next refresh must re-read everything from Telegram.
            override fun onDestructiveMigration(db: SupportSQLiteDatabase) {
                prefs.lastMsgId = 0L
            }
        })
        .build()
    val bridge = TgBridge()
    val repo = Repository(this)
    val engine = TransferEngine(this)
}
