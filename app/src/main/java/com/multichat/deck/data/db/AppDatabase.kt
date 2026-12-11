package com.multichat.deck.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        DeckChatEntity::class,
        ChatMessageEntity::class,
        TaggedReplyEntity::class,
        SeenChatEntity::class,
        QuickReplyEntity::class,
        BridgeLogEntity::class
    ],
    version = 3,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun deckChatDao(): DeckChatDao
    abstract fun chatMessageDao(): ChatMessageDao
    abstract fun taggedReplyDao(): TaggedReplyDao
    abstract fun seenChatDao(): SeenChatDao
    abstract fun quickReplyDao(): QuickReplyDao
    abstract fun bridgeLogDao(): BridgeLogDao

    companion object {
        private const val DB_NAME = "multichat_deck.db"

        @Volatile
        private var INSTANCE: AppDatabase? = null

        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE deck_chats ADD COLUMN colorLabelIndex INTEGER")
                db.execSQL("ALTER TABLE deck_chats ADD COLUMN snoozedUntilMs INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE chat_messages ADD COLUMN reactionEmoji TEXT")
            }
        }

        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE chat_messages ADD COLUMN whatsappMessageId TEXT")
            }
        }

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    DB_NAME
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
