package app.chatme.data

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.chatme.core.Cap
import app.chatme.core.ListedModel
import app.chatme.secure.Keys
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class Phase2DataTest {
    private lateinit var db: AppDb
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val keys = Keys(context)
    private val id = "phase2-${UUID.randomUUID()}"
    private lateinit var dir: File

    @Before fun setup() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(context, AppDb::class.java).build()
        dir = File(context.cacheDir, id).apply { check(mkdirs()) }
        db.providers().upsert(ProviderEntity(id, "test", "https://example.com/v1", "openai", 1, 1))
    }

    @After fun cleanup() = runBlocking {
        keys.delete(id)
        db.close()
        dir.listFiles()!!.forEach { check(it.delete()) }
        check(dir.delete())
    }

    @Test fun modelRefreshDistinguishesMissingAndEmptyAndNotifiesObservers() = runBlocking {
        val model = ListedModel("remote", "Model", Cap.UNKNOWN, null, null, listOf("low", "high"))
        mergeModels(db, id, listOf(model), 1)
        val original = db.models().forProvider(id).single()
        mergeModels(db, id, listOf(model.copy(efforts = null)), 2)
        assertEquals("low,high", db.models().get(original.id)!!.efforts)
        val changed = async { withTimeout(5000) { db.models().observeAll().first { it.single().efforts == "default" } } }
        mergeModels(db, id, listOf(model.copy(efforts = emptyList())), 3)
        assertEquals(original.id, changed.await().single().id)
        mergeModels(db, id, emptyList(), 4)
        assertTrue(db.models().get(original.id)!!.removed)
    }

    @Test fun startupRemovesOnlyUnownedFilesAndMarksInterruptedReplies() = runBlocking {
        val retained = File(dir, "retained").apply { writeText("message") }
        val draft = File(dir, "draft").apply { writeText("draft") }
        val orphan = File(dir, "orphan").apply { writeText("orphan") }
        db.chat().upsertConversation(ConversationEntity("c", "draft", id, null, 1, 1, draftText = "待发送"))
        db.chat().upsertAttachment(AttachmentEntity("kept", "u", "c", "x", "text/plain", retained.path, 1))
        db.chat().upsertAttachment(AttachmentEntity("draft", null, "c", "x", "text/plain", draft.path, 1))
        db.chat().upsertMessage(MessageEntity("r", "c", "u", "assistant", "", 1, true, "streaming"))
        withContext(Dispatchers.IO) { recoverStorage(db, dir) }
        assertTrue(retained.exists())
        assertTrue(draft.exists())
        assertFalse(orphan.exists())
        assertEquals(2, db.chat().allAttachments().size)
        assertEquals("interrupted", db.chat().messages("c").single().status)
    }

    @Test fun existingModelRetainsItsIdAndCustomSettingsAcrossCatalogRefreshAndEdits() = runBlocking {
        val listed = ListedModel("remote", "Original", Cap.YES, 8192, null)
        mergeModels(db, id, listOf(listed), 1)
        val original = db.models().forProvider(id).single()
        db.chat().upsertConversation(ConversationEntity("chat", "history", id, original.id, 1, 1))
        val tier = ModelTier("tier", "快", listed.id)
        val profile = original.copy(displayName = "My model", tiers = listOf(tier), defaultTierId = tier.id)
        saveModelProfile(db, profile, editing = true)
        mergeModels(db, id, listOf(listed.copy(displayName = "Service name")), 2)
        saveModelProfile(db, profile.copy(displayName = "Renamed"), editing = true)
        val rows = db.models().forProvider(id)
        val edited = rows.single { it.isProfile }
        assertEquals(original.id, db.chat().conversation("chat")!!.modelId)
        assertEquals(original.id, edited.id)
        assertEquals("Renamed", edited.displayName)
        assertEquals(listOf(tier), edited.tiers)
        assertEquals(rows.single { !it.isProfile }, edited.resolveTarget(tier.id, rows))
        assertEquals("Service name", edited.resolveTarget(tier.id, rows)!!.displayName)
    }

    @Test fun saveUpdateAndDeleteKeepHistoricalSelections() = runBlocking {
        keys.put(id, "old-key")
        db.chat().upsertConversation(ConversationEntity("c", "history", id, "m", 1, 1))
        db.models().upsert(listOf(ModelEntity("m", id, "remote", "Model", "UNKNOWN", "unknown", null, null, "", false, 1)))
        val saved = saveProvider(db, keys, id, ProviderInput.parse("new", "https://other.example/v1", "new-key"))
        assertEquals(id, saved.id)
        assertEquals(1L, saved.revision)
        assertEquals("new-key", keys.get(id))
        assertTrue(db.models().get("m")!!.removed)
        deleteProvider(db, keys, id)
        assertNull(db.providers().get(id))
        assertNull(keys.get(id))
        assertEquals(id, db.chat().conversation("c")!!.providerId)
        assertEquals("m", db.chat().conversation("c")!!.modelId)
    }

    @Test fun copyingAConnectionKeepsKeysEndpointsAndCatalogsIndependent() = runBlocking {
        val source = db.providers().get(id)!!
        keys.put(id, "first-key")
        val listed = ListedModel("shared", "Demo", Cap.YES, 8192, null)
        mergeModels(db, id, listOf(listed), 1)
        val base = db.models().forProvider(id).single()
        val first = base.copy(id = "first", isProfile = true)
        saveModelProfile(db, first, editing = false)
        val second = first.copy(id = "second", displayName = "Second")
        val copied = saveConfiguredModel(db, keys, source, null,
            ProviderInput.parse(source.name, source.baseUrl, "first-key"), null) { second.copy(providerId = it) }
        try {
            assertNotEquals(id, copied.id)
            val copyCatalog = db.models().forProvider(copied.id)
            assertEquals("YES", copyCatalog.single { it.isProfile }.resolveTarget(null, copyCatalog)?.vision)
            val otherUrl = "https://second.example/v1"
            val updated = saveConfiguredModel(db, keys, copied, second.id,
                ProviderInput.parse(source.name, otherUrl, "second-key"), null) { second.copy(providerId = it) }
            assertEquals(copied.id, updated.id)
            assertEquals(source, db.providers().get(id))
            assertEquals(source to "first-key", providerCredentials(db, id, keys::get))
            assertEquals(updated to "second-key", providerCredentials(db, updated.id, keys::get))
            assertTrue(db.models().get(second.id)!!.manualBase)
            assertEquals("YES", db.models().get(base.id)!!.vision)
            deleteProvider(db, keys, updated.id)
            assertEquals("first-key", keys.get(id))
            assertNull(keys.get(updated.id))
        } finally { keys.delete(copied.id) }
    }

    @Test fun failedLegacySplitRollsBackBothHistoryAndNewCredential() = runBlocking {
        val source = db.providers().get(id)!!
        keys.put(id, "shared-key")
        val a = ModelEntity("a", id, "model", "A", "UNKNOWN", "unknown", null, null, removed = false,
            updatedAt = 1, isProfile = true, manualBase = true)
        db.models().upsert(listOf(a, a.copy(id = "b")))
        db.chat().upsertConversation(ConversationEntity("c", "history", id, a.id, 1, 1))
        var destination: String? = null
        try {
            saveConfiguredModel(db, keys, source, a.id, ProviderInput.parse(source.name, source.baseUrl, "new-key"), null) {
                destination = it
                a.copy(providerId = it, visionModelId = "absent")
            }
            fail("Unavailable route should abort the save")
        } catch (e: IllegalArgumentException) { assertTrue(e.message.orEmpty().contains("识图模型")) }
        assertNotNull(destination)
        assertNull(keys.get(destination!!))
        assertEquals(listOf(source), db.providers().all())
        assertEquals(id, db.chat().conversation("c")!!.providerId)
        assertEquals(a, db.models().get("a"))
        assertEquals("shared-key", keys.get(id))
    }

    @Test fun databaseWriteFailureRestoresOldKeyAndConfiguration() = runBlocking {
        keys.put(id, "old-key")
        db.openHelper.writableDatabase.execSQL("CREATE TRIGGER reject_provider BEFORE INSERT ON providers BEGIN SELECT RAISE(ABORT, 'test failure'); END")
        try {
            saveProvider(db, keys, id, ProviderInput.parse("new", "https://example.com/v1", "new-key"))
            fail("write should fail")
        } catch (e: android.database.sqlite.SQLiteException) { assertNotNull(e.message) }
        assertEquals("old-key", keys.get(id))
        assertEquals("test", db.providers().get(id)!!.name)
    }

    @Test fun modelMergeRollsBackIfMarkingRemovedFails() = runBlocking {
        val model = ListedModel("remote", "Original", Cap.UNKNOWN, null, null)
        mergeModels(db, id, listOf(model), 1)
        db.openHelper.writableDatabase.execSQL("CREATE TRIGGER reject_removal BEFORE UPDATE ON models WHEN NEW.removed=1 BEGIN SELECT RAISE(ABORT, 'test failure'); END")
        try {
            mergeModels(db, id, listOf(model.copy(id = "new", displayName = "New")), 2)
            fail("merge should fail")
        } catch (e: android.database.sqlite.SQLiteException) { assertNotNull(e.message) }
        val retained = db.models().forProvider(id).single()
        assertEquals("remote", retained.remoteId)
        assertFalse(retained.removed)
    }

    @Test fun deleteFailureRestoresKeyAndKeepsProvider() = runBlocking {
        keys.put(id, "old-key")
        db.openHelper.writableDatabase.execSQL("CREATE TRIGGER reject_delete BEFORE DELETE ON providers BEGIN SELECT RAISE(ABORT, 'test failure'); END")
        try {
            deleteProvider(db, keys, id)
            fail("delete should fail")
        } catch (e: android.database.sqlite.SQLiteException) { assertNotNull(e.message) }
        assertEquals("old-key", keys.get(id))
        assertEquals("test", db.providers().get(id)!!.name)
    }

    @Test fun diskReopenRetainsDraftFilesAndInterruptedCheckpoint() = runBlocking {
        val name = "phase2b-reopen-${UUID.randomUUID()}"
        val draft = File(dir, "saved-draft").apply { writeText("print('恢复')") }
        val image = File(dir, "saved-message").apply { writeText("message fixture") }
        val first = Room.databaseBuilder(context, AppDb::class.java, name).build()
        try {
            first.chat().upsertConversation(ConversationEntity("c", "restart", id, null, 1, 1, draftText = "未发出的文字"))
            first.chat().upsertAttachment(AttachmentEntity("draft", null, "c", "code.py", "text/plain", draft.path, 1))
            first.chat().upsertAttachment(AttachmentEntity("image", "u", "c", "image.png", "image/png", image.path, 1))
            first.chat().upsertMessage(MessageEntity("r", "c", "u", "assistant", "", 1, true, "streaming"))
            first.chat().checkpoint("r", "已保存的片段")
        } finally { first.close() }
        val reopened = Room.databaseBuilder(context, AppDb::class.java, name).build()
        try {
            withContext(Dispatchers.IO) { recoverStorage(reopened, dir) }
            assertEquals("未发出的文字", reopened.chat().latestDraft()!!.draftText)
            assertEquals("已保存的片段", reopened.chat().messages("c").single().text)
            assertEquals("interrupted", reopened.chat().messages("c").single().status)
            assertTrue(draft.exists())
            assertTrue(image.exists())
            assertEquals("print('恢复')", draft.readText())
            assertEquals(2, reopened.chat().attachments("c").size)
        } finally { reopened.close(); context.deleteDatabase(name) }
    }

    @Test fun corruptKeyDoesNotPreventDatabaseReadAndCanBeReplaced() = runBlocking {
        val encrypted = context.getSharedPreferences("chatme.keys", 0)
        val oldEntries = encrypted.all.keys.toSet()
        keys.put(id, "old-key")
        val entry = (encrypted.all.keys - oldEntries).single { !it.startsWith("__androidx_security_crypto_") }
        val before = encrypted.getString(entry, null)!!
        try {
            assertTrue(encrypted.edit().putString(entry, "corrupted-ciphertext").commit())
            assertEquals("test", db.providers().get(id)!!.name)
            // Creating Keys remains safe; reading the damaged entry fails at the IO boundary.
            val reopened = Keys(context)
            try { reopened.get(id); fail("corrupted key must fail")
            } catch (e: SecurityException) { assertNotNull(e.message) }
        } finally {
            assertTrue(encrypted.edit().putString(entry, before).commit())
        }
        keys.put(id, "replacement")
        assertEquals("replacement", keys.get(id))
    }
}
