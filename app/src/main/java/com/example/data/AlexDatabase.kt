package com.example.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import com.example.model.ChatMessage
import com.example.model.ExecutedActionLog
import com.example.model.QuickRoutine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

@Entity(tableName = "chat_messages")
data class ChatMessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val isFromUser: Boolean,
    val text: String,
    val intentSummary: String,
    val speechText: String,
    val actionsJson: String,
    val timestampMillis: Long,
    val isError: Boolean
) {
    fun toDomain(): ChatMessage = ChatMessage(
        id = id,
        isFromUser = isFromUser,
        text = text,
        intentSummary = intentSummary,
        speechText = speechText,
        actions = ExecutedActionLog.listFromJsonString(actionsJson),
        timestampMillis = timestampMillis,
        isError = isError
    )

    companion object {
        fun fromDomain(msg: ChatMessage): ChatMessageEntity = ChatMessageEntity(
            id = msg.id,
            isFromUser = msg.isFromUser,
            text = msg.text,
            intentSummary = msg.intentSummary,
            speechText = msg.speechText,
            actionsJson = ExecutedActionLog.listToJsonString(msg.actions),
            timestampMillis = msg.timestampMillis,
            isError = msg.isError
        )
    }
}

@Entity(tableName = "quick_routines")
data class QuickRoutineEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val title: String,
    val command: String,
    val category: String,
    val isPinned: Boolean
) {
    fun toDomain(): QuickRoutine = QuickRoutine(
        id = id,
        title = title,
        command = command,
        category = category,
        isPinned = isPinned
    )
}

@Dao
interface ChatDao {
    @Query("SELECT * FROM chat_messages ORDER BY timestampMillis ASC, id ASC")
    fun observeMessages(): Flow<List<ChatMessageEntity>>

    @Query("SELECT * FROM chat_messages ORDER BY timestampMillis DESC, id DESC LIMIT :limit")
    suspend fun getRecentMessages(limit: Int = 12): List<ChatMessageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessage(entity: ChatMessageEntity): Long

    @Query("DELETE FROM chat_messages")
    suspend fun clearAll()
}

@Dao
interface RoutineDao {
    @Query("SELECT * FROM quick_routines ORDER BY isPinned DESC, id ASC")
    fun observeRoutines(): Flow<List<QuickRoutineEntity>>

    @Query("SELECT COUNT(*) FROM quick_routines")
    suspend fun countRoutines(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRoutine(entity: QuickRoutineEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(entities: List<QuickRoutineEntity>)

    @Query("DELETE FROM quick_routines WHERE id = :id")
    suspend fun deleteById(id: Long)
}

@Database(
    entities = [ChatMessageEntity::class, QuickRoutineEntity::class],
    version = 1,
    exportSchema = false
)
abstract class AlexDatabase : RoomDatabase() {
    abstract fun chatDao(): ChatDao
    abstract fun routineDao(): RoutineDao

    companion object {
        @Volatile
        private var INSTANCE: AlexDatabase? = null

        fun getInstance(context: Context): AlexDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AlexDatabase::class.java,
                    "alex_assistant.db"
                ).build().also { INSTANCE = it }
            }
        }
    }
}

class AlexRepository(private val db: AlexDatabase) {
    val messagesFlow: Flow<List<ChatMessage>> = db.chatDao().observeMessages()
        .map { list -> list.map { it.toDomain() } }

    val routinesFlow: Flow<List<QuickRoutine>> = db.routineDao().observeRoutines()
        .map { list -> list.map { it.toDomain() } }

    suspend fun ensureStarterRoutines() {
        if (db.routineDao().countRoutines() == 0) {
            db.routineDao().insertAll(
                listOf(
                    QuickRoutineEntity(
                        title = "Instagram DM",
                        command = "Open Instagram and send Tahir hi",
                        category = "Messaging",
                        isPinned = true
                    ),
                    QuickRoutineEntity(
                        title = "WhatsApp Ping",
                        command = "WhatsApp pe Ali ko message bhejo Assalam o Alaikum",
                        category = "Messaging",
                        isPinned = true
                    ),
                    QuickRoutineEntity(
                        title = "Morning Alarm",
                        command = "Set an alarm for 7:00 AM labeled Morning Routine",
                        category = "Clock",
                        isPinned = false
                    ),
                    QuickRoutineEntity(
                        title = "YouTube Music",
                        command = "Play relaxing lo-fi beats on YouTube",
                        category = "Media",
                        isPinned = false
                    ),
                    QuickRoutineEntity(
                        title = "Wi-Fi Settings",
                        command = "Open Wi-Fi settings",
                        category = "System",
                        isPinned = false
                    )
                )
            )
        }
    }

    suspend fun saveMessage(message: ChatMessage): Long {
        return db.chatDao().insertMessage(ChatMessageEntity.fromDomain(message))
    }

    suspend fun getRecentConversation(limit: Int = 10): List<ChatMessage> {
        return db.chatDao().getRecentMessages(limit).reversed().map { it.toDomain() }
    }

    suspend fun clearConversation() {
        db.chatDao().clearAll()
    }

    suspend fun addRoutine(title: String, command: String, category: String, isPinned: Boolean = false) {
        db.routineDao().insertRoutine(
            QuickRoutineEntity(
                title = title.trim(),
                command = command.trim(),
                category = category.trim(),
                isPinned = isPinned
            )
        )
    }

    suspend fun deleteRoutine(id: Long) {
        db.routineDao().deleteById(id)
    }
}
