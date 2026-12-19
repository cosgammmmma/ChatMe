package app.chatme.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

const val SYSTEM_PROMPT_ID = 1L
const val MODEL_NAME_TOKEN = "{模型显示名称}"
const val DEFAULT_SYSTEM_TEXT =
    "你是恰米（ChatMe），一个可靠、直白、乐于帮忙的手机 AI 助手，当前使用的模型是 $MODEL_NAME_TOKEN。请优先用清晰易懂的语言直接回答用户问题；不确定时如实说明，不编造事实。"

@Entity(tableName = "prompts")
data class PromptEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val body: String,
    val enabled: Boolean = true,
)

@Dao
interface PromptDao {
    @Query("SELECT * FROM prompts ORDER BY id")
    fun observe(): Flow<List<PromptEntity>>

    @Query("SELECT * FROM prompts ORDER BY id")
    suspend fun all(): List<PromptEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(prompt: PromptEntity): Long

    @Insert
    suspend fun insert(prompt: PromptEntity): Long

    @Query("UPDATE prompts SET name = :name, body = :body WHERE id = :id")
    suspend fun edit(id: Long, name: String, body: String)

    @Query("UPDATE prompts SET enabled = :enabled WHERE id = :id")
    suspend fun setEnabled(id: Long, enabled: Boolean)

    @Query("DELETE FROM prompts WHERE id = :id AND id != $SYSTEM_PROMPT_ID")
    suspend fun delete(id: Long)
}

internal fun compilePrompts(prompts: List<PromptEntity>, modelName: String?): String =
    prompts.asSequence()
        .filter { it.enabled && it.body.isNotBlank() }
        .joinToString("\n\n") {
            val body = it.body.trim()
            if (modelName == null) body else body.replace(MODEL_NAME_TOKEN, modelName)
        }
