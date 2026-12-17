package com.dastjerdi.phoneassistant.data

import android.content.Context
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "tasks")
data class AssistantTask(
    @PrimaryKey val id: String,
    val instruction: String,
    val status: String,
    val createdAt: Long,
    val detail: String = "",
    val priority: Int = 0,
    val attachmentUri: String? = null
)

@Entity(tableName = "task_steps", indices = [Index(value = ["taskId"])])
data class TaskStep(
    @PrimaryKey val id: String,
    val taskId: String,
    val title: String,
    val status: String = "در انتظار",
    val detail: String = "",
    val position: Int = 0
)

@Dao
interface TaskDao {
    @Query("SELECT * FROM tasks ORDER BY priority DESC, createdAt DESC")
    fun observeTasks(): Flow<List<AssistantTask>>

    @Query("SELECT * FROM tasks WHERE id = :id LIMIT 1")
    suspend fun getTask(id: String): AssistantTask?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putTask(task: AssistantTask)

    @Query("UPDATE tasks SET status=:status, detail=:detail WHERE id=:id")
    suspend fun updateTask(id: String, status: String, detail: String)

    @Query("DELETE FROM tasks WHERE id=:id")
    suspend fun deleteTask(id: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putSteps(steps: List<TaskStep>)

    @Query("SELECT * FROM task_steps WHERE taskId=:taskId ORDER BY position")
    fun observeSteps(taskId: String): Flow<List<TaskStep>>

    @Query("UPDATE task_steps SET status=:status, detail=:detail WHERE id=:id")
    suspend fun updateStep(id: String, status: String, detail: String)

    @Query("DELETE FROM task_steps WHERE taskId=:taskId")
    suspend fun deleteSteps(taskId: String)
}

@Database(entities = [AssistantTask::class, TaskStep::class], version = 2, exportSchema = false)
abstract class TaskDatabase : RoomDatabase() {
    abstract fun taskDao(): TaskDao

    companion object {
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE tasks ADD COLUMN attachmentUri TEXT")
            }
        }
        @Volatile private var instance: TaskDatabase? = null
        fun get(context: Context): TaskDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext,
                TaskDatabase::class.java,
                "bozghale_tasks.db"
            ).addMigrations(MIGRATION_1_2).build().also { instance = it }
        }
    }
}
