package app.chatme.ui

import app.chatme.runtime.*

import app.chatme.documents.*

import app.chatme.data.ProviderAdapter

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.chatme.core.Cap
import app.chatme.core.DocBlock
import app.chatme.core.docxOf
import app.chatme.data.AppDb
import app.chatme.data.ConversationEntity
import app.chatme.data.ModelEntity
import app.chatme.data.ProviderEntity
import app.chatme.net.Api
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class DocumentIntegrationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var pickedDir: File

    @Before
    fun setup() {
        ensurePdfBoxInit(context)
        pickedDir = File(context.cacheDir, "doc-test-${UUID.randomUUID()}").apply { check(mkdirs()) }
    }

    @After
    fun cleanup() {
        pickedDir.listFiles()?.forEach { check(it.delete()) }
        if (pickedDir.exists()) check(pickedDir.delete())
    }

    @Test
    fun textPdfExtractsPagesSupportsRangeSelectionAndRejectsSilentTruncation() = runBlocking {
        val pdf = createTextPdf(listOf("Page One Alpha", "Page Two Beta", "Page Three Gamma"))
        val full = withContext(Dispatchers.IO) { inspectPdf(pdf) }
        assertTrue(full.meta.ready)
        assertEquals(listOf(1, 2, 3), full.meta.textPages)
        assertTrue(full.meta.scannedPages.isEmpty())
        assertTrue(full.text!!.contains("Page One Alpha"))
        assertTrue(full.text!!.contains("Page Three Gamma"))

        val subset = withContext(Dispatchers.IO) { inspectPdf(pdf, pageSpec = "1,3", mode = PdfMode.TEXT) }
        assertTrue(subset.meta.ready)
        assertEquals("1,3", subset.meta.rangeSpec)
        assertTrue(subset.text!!.contains("Page One Alpha"))
        assertFalse(subset.text!!.contains("Page Two Beta"))
        assertTrue(subset.text!!.contains("Page Three Gamma"))

        // Oversized text PDF auto-chunks within budget and labels covered/remaining pages.
        val hugeLine = "X".repeat(80)
        val hugePage = (1..700).joinToString("\n") { hugeLine } // ~56k chars/page -> 3 pages > 128k
        val oversized = createTextPdf(listOf(hugePage, hugePage, hugePage))
        val chunked = withContext(Dispatchers.IO) { inspectPdf(oversized) }
        assertTrue(chunked.meta.ready)
        assertNotNull(chunked.text)
        assertTrue(chunked.text!!.length <= MAX_DOC_CHARS)
        assertEquals(listOf(1, 2), chunked.meta.selectedUnits)
        assertTrue(chunked.text!!.contains("[自动分段说明："))
        assertTrue(chunked.meta.notes.joinToString("\n").contains("剩余第 3 页"))
        val narrowed = withContext(Dispatchers.IO) { inspectPdf(oversized, pageSpec = "3", mode = PdfMode.TEXT) }
        assertTrue(narrowed.meta.ready)
        assertEquals(listOf(3), narrowed.meta.selectedUnits)
        assertTrue(narrowed.text!!.length > 50_000)
    }

    @Test
    fun scannedPdfNeverReportsBlankAndWorksWithRealOfflineMlKitOcrAndImageExport() = runBlocking {
        val scanned = createScannedPdf(listOf("ChatMe 测试文档 2026", "Second Page OCR"))
        // Default auto-decision without confirmed vision runs real offline ML Kit OCR automatically!
        val autoOcr = withContext(Dispatchers.IO) { inspectPdf(scanned) }
        assertTrue("Auto OCR should succeed: ${autoOcr.meta.blockingReason}", autoOcr.meta.ready)
        assertEquals(PdfMode.OCR, autoOcr.meta.pdfMode)
        assertTrue(autoOcr.meta.textPages.isEmpty())
        assertEquals(listOf(1, 2), autoOcr.meta.scannedPages)
        val recognized = autoOcr.text!!
        assertTrue("Expected OCR text to contain 2026 or ChatMe or 测试, got: $recognized",
            recognized.contains("2026") || recognized.contains("ChatMe") || recognized.contains("测试"))

        // Auto-decision with confirmed vision model exports rendered PNG pages automatically.
        val autoImg = withContext(Dispatchers.IO) {
            inspectPdf(scanned, pickedDir = pickedDir, modelVision = Cap.YES)
        }
        assertTrue(autoImg.meta.ready)
        assertEquals(PdfMode.IMAGES, autoImg.meta.pdfMode)
        assertEquals(2, autoImg.meta.renderedImages.size)
        autoImg.meta.renderedImages.forEach { path ->
            val checked = inspectImage(PendingFile("page.png", "image/png", path))
            assertEquals("image/png", checked.mime)
        }

        // Explicitly choosing TEXT mode on scanned page still refuses without calling it blank.
        val textAttempt = withContext(Dispatchers.IO) { inspectPdf(scanned, pageSpec = "1", mode = PdfMode.TEXT) }
        assertFalse(textAttempt.meta.ready)
        assertTrue(textAttempt.meta.blockingReason.contains("无文字层"))
        assertTrue(textAttempt.meta.blockingReason.contains("非空白文档"))
    }

    @Test
    fun hybridPdfIdentifiesTextAndScannedPagesSeparately() = runBlocking {
        val hybrid = createHybridPdf("Text Layer Page One", "Scanned Page Two 9876")
        val initial = withContext(Dispatchers.IO) { inspectPdf(hybrid) }
        assertTrue(initial.meta.ready)
        assertEquals(listOf(1), initial.meta.textPages)
        assertEquals(listOf(2), initial.meta.scannedPages)
        assertTrue(initial.text!!.contains("Text Layer Page One"))
        assertTrue(initial.meta.notes.joinToString("\n").contains("第 2 页无文字层"))

        val ocrPage2 = withContext(Dispatchers.IO) { inspectPdf(hybrid, pageSpec = "2", mode = PdfMode.OCR) }
        assertTrue(ocrPage2.meta.ready)
        assertTrue(ocrPage2.text!!.contains("9876") || ocrPage2.text!!.contains("Scanned"))
    }

    @Test
    fun rejectsCorruptEncryptedOverPageLimitPdfAndSupportsOffMainCancellation() = runBlocking {
        // Corrupt PDF
        val corrupt = File(pickedDir, "corrupt.pdf").apply { writeText("%PDF-1.7\nnot valid pdf body") }
        try {
            withContext(Dispatchers.IO) { inspectPdf(corrupt) }
            fail("corrupt PDF must fail")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("损坏"))
        }

        // Encrypted PDF
        val encrypted = File(pickedDir, "encrypted.pdf")
        PDDocument().use { doc ->
            doc.addPage(PDPage())
            doc.protect(StandardProtectionPolicy("owner-pass", "user-pass", AccessPermission()))
            doc.save(encrypted)
        }
        try {
            withContext(Dispatchers.IO) { inspectPdf(encrypted) }
            fail("encrypted PDF must fail")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("加密"))
        }

        // Over 100 pages
        val tooManyPages = File(pickedDir, "many.pdf")
        PDDocument().use { doc ->
            repeat(MAX_PDF_PAGES + 1) { doc.addPage(PDPage()) }
            doc.save(tooManyPages)
        }
        try {
            withContext(Dispatchers.IO) { inspectPdf(tooManyPages) }
            fail("over-page-limit PDF must fail")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("$MAX_PDF_PAGES"))
        }

        // Off-main-thread cancellation during slow OCR
        val scanned = createScannedPdf(listOf("Slow Page"))
        val started = CompletableDeferred<Unit>()
        val never = CompletableDeferred<String>()
        val job = async(Dispatchers.IO) {
            inspectPdf(scanned, pageSpec = "1", mode = PdfMode.OCR) {
                started.complete(Unit)
                never.await()
            }
        }
        withTimeout(5000) { started.await() }
        withContext(Dispatchers.Main) { assertFalse(job.isCompleted) }
        withTimeout(3000) { job.cancelAndJoin() }
        assertTrue(job.isCancelled)
    }

    @Test fun pausedOcrDoesNotBlockDraftOrResurrectRemovedSource() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDb::class.java).build()
        val store = ViewModelStore()
        val started = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        try {
            for (id in listOf("a", "b")) db.chat().upsertConversation(ConversationEntity(id, id, null, null, 1, 1))
            suspend fun window(id: String) = withContext(Dispatchers.Main) {
                ChatViewModel(db, ProviderAdapter(db, Api()) { null }, { "" }, pickedDir, { "" }, tools = testCapabilities().tools, ocr = {
                    started.complete(Unit); resume.await(); "late"
                }).also { store.put(id, it); it.open(id) }
            }
            val a = window("a")
            val b = window("b")
            val pdf = createTextPdf(listOf("pause"))
            withTimeout(10000) {
                a.state.first { !it.loading && !it.recovering }
                b.state.first { !it.loading && !it.recovering }
                withContext(Dispatchers.Main) { a.attach("a", PendingFile("slow.pdf", PDF_MIME, pdf.path)) }
                a.state.first { it.pending.isNotEmpty() }
                withContext(Dispatchers.Main) { a.configureDocument(pdf.path, PdfMode.OCR, "1") }
                started.await()
                withContext(Dispatchers.Main) { b.editDraft("independent"); a.removeAttachment(pdf.path) }
                withTimeout(5000) { while (db.chat().conversation("b")?.draftText != "independent") delay(10) }
                db.admission.writes.withLock {
                    assertEquals("independent", db.chat().conversation("b")!!.draftText)
                    assertTrue(db.chat().attachments("a").isEmpty())
                    assertTrue(pdf.exists())
                }
                resume.complete(Unit)
                a.state.first { !it.importing }
                assertTrue(db.chat().attachments("a").isEmpty())
            }
        } finally { resume.complete(Unit); store.clearAndJoin(); db.close() }
    }

    @Test fun documentDraftRestoresExactUnitsAndRejectsChangedSource() = runBlocking {
        val pdf = createTextPdf(listOf("FIRST", "SECOND"))
        val docx = File(pickedDir, "selection.docx").apply {
            writeBytes(docxOf(listOf(DocBlock("first"), DocBlock("second"))))
        }
        for ((file, parsed) in listOf(pdf to inspectPdf(pdf, "2", PdfMode.IMAGES, pickedDir), docx to inspectDocx(docx, "2"))) {
            val input = PendingFile(file.name, parsed.mime, file.path)
            val frozen = input.copy(text = parsed.text, doc = parsed.meta).freezeDocument()
            val raw = frozen.documentJson()
            assertFalse(input.restoreDocument(null, pickedDir).doc!!.ready)
            assertTrue(runCatching { input.restoreDocument("{", pickedDir) }.isFailure)
            val restored = input.restoreDocument(raw, pickedDir)
            assertEquals(listOf(2), restored.doc!!.selectedUnits)
            assertEquals(frozen.doc, restored.doc)
            assertEquals(frozen.text, restored.text)
            file.appendText("changed")
            assertFalse(input.restoreDocument(raw, pickedDir).doc!!.ready)
            assertTrue(file.delete())
            assertTrue(runCatching { input.restoreDocument(raw, pickedDir) }.isFailure)
        }
    }

    @Test
    fun viewModelEndToEndDocxAndScannedPdfImagesFollowVisionRulesAndCleanUp() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDb::class.java).build()
        val store = ViewModelStore()
        val cert = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
        val serverCerts = HandshakeCertificates.Builder().heldCertificate(cert).build()
        val clientCerts = HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        val server = MockWebServer()
        server.useHttps(serverCerts.sslSocketFactory(), false)
        server.start()
        try {
            val api = Api(
                OkHttpClient.Builder()
                    .sslSocketFactory(clientCerts.sslSocketFactory(), clientCerts.trustManager)
                    .readTimeout(0, TimeUnit.MILLISECONDS)
                    .build(),
            )
            val textOnly = ModelEntity("m-no", "p", "text-only", "仅文字模型", "NO", "manual", null, null, "", false, 1)
            val unknownVision = ModelEntity("m-unk", "p", "vision-unk", "未知模型", "UNKNOWN", "unknown", null, null, "", false, 1)
            db.providers().upsert(ProviderEntity("p", "测试服务", server.url("/v1").toString(), "openai", 1, 1))
            db.models().upsert(listOf(textOnly, unknownVision))
            db.chat().upsertConversation(ConversationEntity("c", "文档测试", "p", "m-no", 1, 1))

            suspend fun freshVm() = withContext(Dispatchers.Main) {
                ChatViewModel(db, ProviderAdapter(db, api) { "key" }, { "" }, pickedDir, { "" }, tools = testCapabilities().tools, ocr = { "模拟OCR正文" }).also {
                    store.put("chat", it)
                }
            }
            var vm = freshVm()
            withContext(Dispatchers.Main) { vm.open("c") }
            withTimeout(5000) { vm.state.first { it.conversationId == "c" && !it.loading && !it.recovering } }

            // 1. DOCX works on text-only model
            val docxFile = File(pickedDir, UUID.randomUUID().toString()).apply {
                writeBytes(docxOf(listOf(DocBlock("需求标题", heading = true), DocBlock("正文内容123"))))
            }
            withContext(Dispatchers.Main) { vm.attach("c", PendingFile("plan.docx", DOCX_MIME, docxFile.path)) }
            withTimeout(5000) {
                val s = vm.state.first { it.pending.any { f -> f.path == docxFile.path } || it.notice.isNotEmpty() }
                assertTrue("Expected DOCX attached, notice=${s.notice}", s.pending.any { f -> f.path == docxFile.path })
            }
            withContext(Dispatchers.Main) { vm.configureDocument(docxFile.path, PdfMode.TEXT, "2") }
            withTimeout(5000) { vm.state.first { !it.importing && it.pending.single().doc?.selectedUnits == listOf(2) } }
            store.clearAndJoin()
            vm = freshVm()
            val restoredDoc = withTimeout(5000) { vm.state.first { !it.loading && it.conversationId == "c" } }.pending.single()
            assertEquals(listOf(2), restoredDoc.doc!!.selectedUnits)
            assertFalse(restoredDoc.text!!.contains("需求标题"))
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody("data: {\"choices\":[{\"delta\":{\"content\":\"已读\"}}]}\n\ndata: [DONE]\n\n"))
            withContext(Dispatchers.Main) { vm.send() }
            withTimeout(5000) { vm.state.first { !it.sending && it.messages.size == 2 } }
            val req1 = JSONObject(server.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8())
            assertTrue(req1.getJSONArray("messages").getJSONObject(1).getString("content").contains("正文内容123"))

            // 2. Scanned PDF on NO-vision model automatically runs offline OCR and becomes ready
            val scanned = createScannedPdf(listOf("Scan Page 1"))
            withContext(Dispatchers.Main) { vm.attach("c", PendingFile("scan.pdf", PDF_MIME, scanned.path)) }
            val autoScanned = withTimeout(5000) {
                vm.state.first { s -> s.pending.any { f -> f.path == scanned.path } }
            }.pending.single { it.path == scanned.path }
            assertTrue(autoScanned.doc!!.ready)
            assertEquals(PdfMode.OCR, autoScanned.doc!!.pdfMode)
            assertTrue(autoScanned.text!!.contains("模拟OCR正文"))

            // 3. Configure IMAGES mode -> blocked on NO-vision model (never auto-switches model!)
            withContext(Dispatchers.Main) { vm.configureDocument(scanned.path, PdfMode.IMAGES, "1") }
            val withImg = withTimeout(10_000) {
                vm.state.first { s -> !s.importing && s.pending.any { it.path == scanned.path && it.doc?.pdfMode == PdfMode.IMAGES && it.doc.ready } }
            }
            val renderedPath = withImg.pending.single { it.path == scanned.path }.doc!!.renderedImages.single()
            assertTrue(File(renderedPath).exists())
            store.clearAndJoin()
            app.chatme.data.recoverStorage(db, pickedDir)
            vm = freshVm()
            val restoredPdf = withTimeout(5000) { vm.state.first { !it.loading && it.conversationId == "c" } }.pending.single()
            assertEquals(withImg.pending.single().doc, restoredPdf.doc)
            assertTrue(File(renderedPath).exists())

            withContext(Dispatchers.Main) { vm.send() }
            assertTrue(vm.state.value.notice.contains("不能发送图片"))
            assertEquals("m-no", vm.state.value.model!!.id)
            assertEquals(1, server.requestCount)

            // 4. Switch to OCR cleans up previous rendered PNG automatically
            withContext(Dispatchers.Main) { vm.configureDocument(scanned.path, PdfMode.OCR, "1") }
            withTimeout(10_000) {
                vm.state.first { s -> !s.importing && s.pending.any { it.path == scanned.path && it.doc?.pdfMode == PdfMode.OCR && it.doc.ready } }
            }
            assertFalse("Switching away from IMAGES must delete unreferenced rendered PNG", File(renderedPath).exists())

            // 5. Switch back to IMAGES on UNKNOWN-vision model -> requires confirmation -> sends base64 PNG -> follow-up resends -> deleteChat cleans everything
            withContext(Dispatchers.Main) { vm.pickModel("p", "m-unk") }
            withTimeout(5000) { vm.state.first { it.model?.id == "m-unk" } }
            withContext(Dispatchers.Main) { vm.configureDocument(scanned.path, PdfMode.IMAGES, "1") }
            val readyImg = withTimeout(10_000) {
                vm.state.first { s -> !s.importing && s.pending.any { it.path == scanned.path && it.doc?.pdfMode == PdfMode.IMAGES && it.doc.ready } }
            }
            val sentPngPath = readyImg.pending.single { it.path == scanned.path }.doc!!.renderedImages.single()

            withContext(Dispatchers.Main) { vm.send() }
            assertTrue(vm.state.value.notice.contains("确认"))
            assertEquals(1, server.requestCount)

            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody("data: {\"choices\":[{\"delta\":{\"content\":\"看到图片\"}}]}\n\ndata: [DONE]\n\n"))
            withContext(Dispatchers.Main) { vm.send(confirmed = true) }
            withTimeout(10_000) { vm.state.first { !it.sending && it.messages.size == 4 } }
            val req2 = JSONObject(server.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8()).getJSONArray("messages")
            val contentArr = req2.getJSONObject(3).getJSONArray("content")
            assertTrue(contentArr.getJSONObject(1).getJSONObject("image_url").getString("url").startsWith("data:image/png;base64,"))

            // Delete chat cleans up DOCX, scanned PDF, and rendered PNG
            withContext(Dispatchers.Main) { vm.deleteChat("c") }
            withTimeout(5000) { while (docxFile.exists() || scanned.exists() || File(sentPngPath).exists()) delay(10) }
        } finally {
            store.clearAndJoin()
            server.shutdown()
            db.close()
        }
    }

    private fun createTextPdf(pages: List<String>): File {
        val file = File(pickedDir, "${UUID.randomUUID()}.pdf")
        PDDocument().use { doc ->
            pages.forEach { content ->
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)
                PDPageContentStream(doc, page).use { stream ->
                    stream.beginText()
                    stream.setFont(PDType1Font.HELVETICA, 10f)
                    stream.setLeading(12f)
                    stream.newLineAtOffset(40f, 780f)
                    content.lines().forEach { line ->
                        stream.showText(line)
                        stream.newLine()
                    }
                    stream.endText()
                }
            }
            doc.save(file)
        }
        return file
    }

    private fun createScannedPdf(pageLabels: List<String>): File {
        val file = File(pickedDir, "${UUID.randomUUID()}.pdf")
        PDDocument().use { doc ->
            pageLabels.forEach { label ->
                addImageOnlyPage(doc, label)
            }
            doc.save(file)
        }
        return file
    }

    private fun createHybridPdf(textPageContent: String, scannedPageLabel: String): File {
        val file = File(pickedDir, "${UUID.randomUUID()}.pdf")
        PDDocument().use { doc ->
            val p1 = PDPage(PDRectangle.A4)
            doc.addPage(p1)
            PDPageContentStream(doc, p1).use { stream ->
                stream.beginText()
                stream.setFont(PDType1Font.HELVETICA, 14f)
                stream.newLineAtOffset(50f, 720f)
                stream.showText(textPageContent)
                stream.endText()
            }
            addImageOnlyPage(doc, scannedPageLabel)
            doc.save(file)
        }
        return file
    }

    private fun addImageOnlyPage(doc: PDDocument, textOnImage: String) {
        val page = PDPage(PDRectangle.A4)
        doc.addPage(page)
        val bitmap = Bitmap.createBitmap(900, 300, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.WHITE)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                textSize = 56f
            }
            canvas.drawText(textOnImage, 40f, 160f, paint)
            val xImage = LosslessFactory.createFromImage(doc, bitmap)
            PDPageContentStream(doc, page).use { stream ->
                stream.drawImage(xImage, 40f, 500f, 500f, 166f)
            }
        } finally {
            bitmap.recycle()
        }
    }
}
