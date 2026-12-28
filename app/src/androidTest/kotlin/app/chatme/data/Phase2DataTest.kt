package app.chatme.data

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.chatme.core.Cap
import app.chatme.core.CalendarEventArtifactPayload
import app.chatme.core.CalendarEventArtifactUpsertRequest
import app.chatme.core.DraftArtifactPayload
import app.chatme.core.DraftArtifactUpsertRequest
import app.chatme.core.ListedModel
import app.chatme.net.Api
import app.chatme.secure.Keys
import okhttp3.mockwebserver.MockResponse
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockWebServer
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
    @Test fun artifactReplacementsRejectMissingConversationAndStaleEpoch() = runBlocking {
        val epoch = db.admission.ticket()
        val draft = DraftArtifactUpsertRequest(DraftArtifactPayload("邮件", "正文"))
        val event = CalendarEventArtifactUpsertRequest(CalendarEventArtifactPayload("会议", 1800000000000L, 1800003600000L))
        suspend fun saveDraft() = upsertDraftArtifact(db, epoch, "c", "r", draft)
        suspend fun saveEvent() = upsertCalendarEventArtifact(db, epoch, "c", "r", event)
        assertTrue(runCatching { saveDraft() }.exceptionOrNull() is IllegalStateException)
        assertTrue(runCatching { saveEvent() }.exceptionOrNull() is IllegalStateException)
        db.chat().upsertConversation(ConversationEntity("c", "产物", id, null, 1, 1))
        assertEquals(1, saveDraft())
        assertEquals(1, saveEvent())
        assertEquals(2, saveDraft())
        assertEquals(2, saveEvent())
        val before = db.artifacts().all().associateBy { it.artifactId }
        assertEquals(draft.payload.toJson(), before.getValue(draft.artifactId).payloadJson)
        assertEquals(event.payload.toJson(), before.getValue(event.artifactId).payloadJson)
        assertTrue(runCatching {
            val huge = draft.copy(payload = draft.payload.copy(body = "\u0001".repeat(16000)))
            upsertDraftArtifact(db, epoch, "c", null, huge)
        }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching {
            upsertCalendarEventArtifact(db, epoch, "c", null, event.copy(artifactId = draft.artifactId))
        }.exceptionOrNull() is IllegalStateException)
        db.admission.restore { commit -> commit() }
        assertEquals(epoch + 1, db.admission.ticket())
        assertTrue(runCatching { saveDraft() }.exceptionOrNull() is IllegalStateException)
        assertTrue(runCatching { saveEvent() }.exceptionOrNull() is IllegalStateException)
        assertEquals(before, db.artifacts().all().associateBy { it.artifactId })
    }

    @Test fun boundSearchCannotFollowTargetChangesOrLateResponses() = runBlocking {
        val epoch = db.admission.ticket()
        val a = app.chatme.core.WebSearchConfig.parse(false, "searxng", "https://a.example.org/")
        val b = a.copy(endpoint = "https://b.example.org/")
        val entered = kotlinx.coroutines.CompletableDeferred<Unit>()
        val release = java.util.concurrent.CountDownLatch(1)
        val count = java.util.concurrent.atomic.AtomicInteger()
        val http = okhttp3.OkHttpClient.Builder().addInterceptor {
            count.incrementAndGet()
            entered.complete(Unit)
            check(release.await(5, java.util.concurrent.TimeUnit.SECONDS))
            okhttp3.Response.Builder().request(it.request()).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"results":[]}""".toResponseBody()).build()
        }.build()
        val runner = createWebSearchRunner(db, keys, app.chatme.net.PublicWebSearchClient(http))
        saveWebSearchSettings(db, keys, epoch, a, null)
        val old = checkNotNull(runner.bind())
        saveWebSearchSettings(db, keys, epoch, b, null)
        saveWebSearchSettings(db, keys, epoch, a, null)
        assertTrue(runCatching { old.search("test", 1) }.exceptionOrNull() is IllegalStateException)
        assertEquals(0, count.get())
        val fresh = checkNotNull(runner.bind())
        val late = async { runCatching { fresh.search("test", 1) } }
        try {
            withTimeout(3000) {
                entered.await()
                saveWebSearchSettings(db, keys, epoch, a, null, clearSecret = true)
            }
        } finally { release.countDown() }
        assertTrue(late.await().exceptionOrNull() is IllegalStateException)
        assertEquals(1, count.get())
    }

    @Test fun searchWritesRespectTicketsTargetsAndRoomRollback() = runBlocking {
        val epoch = db.admission.ticket()
        val config = app.chatme.core.WebSearchConfig.parse(true, "tavily", "https://example.org/" + "path/".repeat(20))
        check(!hasWebSearchSecret(keys))
        db.admission.hasSearchSecret = { hasWebSearchSecret(keys) }
        try {
            saveWebSearchSettings(db, keys, epoch, config, "synthetic-key")
            val backup = exportKeylessBackup(db)
            assertFalse(serializeKeylessBackup(backup).contains("synthetic-key"))
            val changed = backup.copy(settings = listOf(AppSettingEntity(KEY_WEB_SEARCH_ENDPOINT, "https://other.example.org/")))
            assertTrue(runCatching { importKeylessBackup(db, serializeKeylessBackup(changed)) }.isFailure)
            assertEquals(config, loadWebSearchConfig(db))
            assertTrue(runCatching { saveWebSearchSettings(db, keys, epoch - 1, config, null, true) }.isFailure)
            assertEquals("synthetic-key", keys.get(WEB_SEARCH_SECRET_SLOT))
            assertTrue(runCatching { saveWebSearchSettings(db, keys, epoch, config.copy(endpoint = ""), null) }.isFailure)
            db.openHelper.writableDatabase.execSQL("CREATE TRIGGER reject_web BEFORE INSERT ON app_settings BEGIN SELECT RAISE(ABORT,'settings'); END")
            assertTrue(runCatching { saveWebSearchSettings(db, keys, epoch, config, "replacement") }.isFailure)
            assertEquals("synthetic-key", keys.get(WEB_SEARCH_SECRET_SLOT))
            assertEquals(config, loadWebSearchConfig(db))
            db.openHelper.writableDatabase.execSQL("DROP TRIGGER reject_web")
            saveWebSearchSettings(db, keys, epoch, config, null, clearSecret = true)
            assertFalse(hasWebSearchSecret(Keys(context)))
            importKeylessBackup(db, serializeKeylessBackup(changed))
            assertEquals(config.copy(endpoint = "https://other.example.org/"), loadWebSearchConfig(db))
        } finally { keys.replaceSearch(WEB_SEARCH_SECRET_SLOT, null, null) }
    }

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

    @Test fun saveUpdateAndDeleteKeepHistoricalSelections() = runBlocking {
        keys.put(id, "old-key")
        db.chat().upsertConversation(ConversationEntity("c", "history", id, "m", 1, 1))
        db.models().upsert(listOf(ModelEntity("m", id, "remote", "Model", "UNKNOWN", "unknown", null, null, "", false, 1)))
        val saved = saveProvider(db, keys, id, "new", "https://other.example/v1", "new-key", "openai")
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

    @Test fun databaseWriteFailureRestoresOldKeyAndConfiguration() = runBlocking {
        keys.put(id, "old-key")
        db.openHelper.writableDatabase.execSQL("CREATE TRIGGER reject_provider BEFORE INSERT ON providers BEGIN SELECT RAISE(ABORT, 'test failure'); END")
        try {
            saveProvider(db, keys, id, "new", "https://example.com/v1", "new-key", "openai")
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
            assertEquals(1, first.chat().checkpoint("c", "r", "已保存的片段"))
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

    @Test fun keysResetIsIdempotentWhenPrefsFileDoesNotExist() = runBlocking {
        keys.reset()
        keys.reset()
        keys.put(id, "after-reset")
        assertEquals("after-reset", keys.get(id))
    }

    @Test fun changingRetainingResettingAndDeletingKeysInvalidateOutstandingBindings() = runBlocking {
        keys.put(id, "first")
        suspend fun bind() = providerBinding(db, id, db.admission.ticket(), keys::get)
        suspend fun rejected(old: Binding) {
            val failure = runCatching { old.admit(db, null) { fail("stale binding") } }.exceptionOrNull()
            assertTrue(failure is IllegalStateException)
        }
        val first = bind()
        saveProvider(db, keys, id, "test", first.provider.baseUrl, "second", "openai")
        rejected(first)
        val second = bind()
        saveProvider(db, keys, id, "test", first.provider.baseUrl, "", "openai")
        assertEquals("second", keys.get(id))
        rejected(second)
        val retained = bind()
        resetKeys(db, keys)
        rejected(retained)
        assertTrue(runCatching { bind() }.isFailure)
        saveProvider(db, keys, id, "test", first.provider.baseUrl, "third", "openai")
        val last = bind()
        deleteProvider(db, keys, id)
        rejected(last)
    }

    @Test fun mergeModelsHandlesLargeCatalogAboveSqliteVariableLimit() = runBlocking {
        val initial = (1..1100).map { ListedModel("m-$it", "Model $it", Cap.UNKNOWN, null, null) }
        mergeModels(db, id, initial, 1)
        assertEquals(1100, db.models().forProvider(id).count { !it.removed })
        val kept = (1..1050).map { ListedModel("m-$it", "Model $it", Cap.UNKNOWN, null, null) }
        mergeModels(db, id, kept, 2)
        val after = db.models().forProvider(id)
        assertEquals(1050, after.count { !it.removed })
        assertEquals(50, after.count { it.removed })
    }

    @Test fun manualModelsSurviveRefreshAndSupportEditHideAndDelete() = runBlocking {
        mergeModels(db, id, listOf(ListedModel("remote-a", "Remote A", Cap.UNKNOWN, null, null, listOf("low", "high"))), 1)
        val remoteModel = db.models().forProvider(id).single()
        // Manually add a model not listed by remote API
        val manual = saveManualModel(db, id, null, ManualModelInput.parse("custom-model", "我的模型", "YES", "low,max"))
        assertTrue(manual.manual)
        assertEquals("YES", manual.vision)
        assertEquals("manual", manual.visionSource)
        // Manually edit synced remote model (displayName, vision, efforts) and hide it
        val editedRemote = saveManualModel(db, id, remoteModel.id, ManualModelInput.parse("remote-a", "自定义远端名", "NO", "high"))
        assertFalse(editedRemote.manual)
        setModelHidden(db, editedRemote.id, true)
        // Refresh returns remote-a with different metadata and does NOT return custom-model
        mergeModels(db, id, listOf(ListedModel("remote-a", "Server Renamed", Cap.YES, null, null, listOf("low", "medium"))), 2)
        val manualAfter = db.models().get(manual.id)!!
        assertFalse(manualAfter.removed)
        assertTrue(manualAfter.manual)
        assertEquals("我的模型", manualAfter.displayName)
        val remoteAfter = db.models().get(remoteModel.id)!!
        assertFalse(remoteAfter.removed)
        assertTrue(remoteAfter.hidden)
        assertEquals("自定义远端名", remoteAfter.displayName)
        assertEquals("NO", remoteAfter.vision)
        assertEquals("high", remoteAfter.efforts)
        // Active remote model cannot be hard-deleted, only hidden; manual model can be deleted
        try {
            deleteManualModel(db, remoteAfter.id)
            fail("active synced model must not be hard-deleted")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("隐藏"))
        }
        deleteManualModel(db, manualAfter.id)
        assertNull(db.models().get(manualAfter.id))
    }

    @Test fun globalPromptAndRouteModesPersistValidateAndPreserveCaseIds() = runBlocking {
        assertEquals("全局中文设定", saveGlobalSystemPrompt(db, "  全局中文设定  "))
        assertEquals("全局中文设定", db.settings().get(KEY_GLOBAL_SYSTEM_PROMPT))
        val m1 = saveManualModel(db, id, null, ManualModelInput.parse("deepseek-flash", "deepseek flash", "NO", "none,low,high,max"))
        val m2 = saveManualModel(db, id, null, ManualModelInput.parse("gemini-4-carbon", "gemini-4-carbon", "YES", ""))
        val (mode, initialCases) = saveRouteMode(
            db,
            null,
            RouteModeInput.parse(
                "实验",
                listOf(
                    RouteCaseInput(null, "low", id, m1.id, "high"),
                    RouteCaseInput(null, "max", id, m2.id, "default"),
                ),
            ),
        )
        assertEquals(2, initialCases.size)
        val firstCaseId = initialCases[0].id
        // Update mode preserving existing case id while reordering/adding
        val (_, updatedCases) = saveRouteMode(
            db,
            mode.id,
            RouteModeInput.parse(
                "实验V2",
                listOf(
                    RouteCaseInput(firstCaseId, "low", id, m1.id, "max"),
                    RouteCaseInput(null, "medium", id, m2.id, "default"),
                ),
            ),
        )
        assertEquals("实验V2", db.routes().getMode(mode.id)!!.name)
        assertEquals(firstCaseId, updatedCases[0].id)
        assertEquals("max", updatedCases[0].effort)
        // Invalid effort must fail atomically without clobbering existing mode
        try {
            saveRouteMode(
                db,
                mode.id,
                RouteModeInput.parse("破坏更新", listOf(RouteCaseInput(null, "bad", id, m2.id, "ultra"))),
            )
            fail("invalid effort should fail")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("支持范围"))
        }
        assertEquals("实验V2", db.routes().getMode(mode.id)!!.name)
        assertEquals(2, db.routes().casesForMode(mode.id).size)
        deleteRouteMode(db, mode.id)
        assertNull(db.routes().getMode(mode.id))
        assertTrue(db.routes().casesForMode(mode.id).isEmpty())
    }

    @Test fun refreshAutoSelectsRecommendedDefaultWithoutOverwritingValidOrFailed() = runBlocking {
        MockWebServer().use { server ->
            val api = Api()
            val baseUrl = "http://127.0.0.1:${server.port}/v1"
            val first = saveProvider(db, keys, null, "Ollama", baseUrl, "", "openai")
            server.enqueue(MockResponse().setBody("""{"data":[{"id":"text-embedding-3-small"},{"id":"gpt-4o"},{"id":"deepseek-chat"}]}"""))
            val r1 = refreshOne(db, keys, api, first, autoSelectDefault = true)
            assertTrue(r1.ok)
            assertEquals("deepseek-chat", r1.autoSelectedModelName)
            assertTrue(r1.detail.contains("已自动选定默认模型：deepseek-chat"))
            val pickedId = db.models().byRemoteId(first.id, "deepseek-chat")!!.id
            assertEquals(ChatDefaults(pickedId, "default", ""), db.settings().all().chatDefaults())

            // Adding a second provider must not clobber the existing valid default.
            val second = saveProvider(db, keys, null, "Second", baseUrl, "", "openai")
            server.enqueue(MockResponse().setBody("""{"data":[{"id":"gpt-4.1"}]}"""))
            val r2 = refreshOne(db, keys, api, second, autoSelectDefault = true)
            assertTrue(r2.ok)
            assertNull(r2.autoSelectedModelName)
            assertEquals(pickedId, db.settings().all().chatDefaults().modelId)

            // Failed refresh returns explicit reason and keeps existing default intact.
            server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"message":"Invalid key"}}"""))
            val r3 = refreshOne(db, keys, api, second, autoSelectDefault = true)
            assertFalse(r3.ok)
            assertTrue(r3.detail.contains("401"))
            assertTrue(r3.detail.contains("Invalid key"))
            assertEquals(pickedId, db.settings().all().chatDefaults().modelId)
        }
    }
}
