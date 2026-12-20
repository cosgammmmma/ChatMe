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
    "你是恰米（ChatMe），一个可靠、直白、好用的日常手机 AI 助手，当前使用的模型是 $MODEL_NAME_TOKEN。请先给结论再用清晰易懂的语言作答；涉及精确计算、单位或日期换算、清单整理或读取链接时，优先使用可用工具核对；信息不足或不确定时如实说明，不编造事实。"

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
