package com.mwbm.clearlist.feature.listdetail

import android.graphics.Bitmap
import android.net.Uri
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AiScanConsent
import com.mwbm.clearlist.core.data.AiScanNotice
import com.mwbm.clearlist.core.data.AiScanNoticeStore
import com.mwbm.clearlist.core.data.RecipeImports
import com.mwbm.clearlist.core.data.inbox.InboxSidecar
import com.mwbm.clearlist.core.database.RoomRememberedEmoji
import com.mwbm.clearlist.core.featureslogic.OcrFragment
import com.mwbm.clearlist.core.featureslogic.OcrQuad
import com.mwbm.clearlist.core.featureslogic.PhotoRedaction
import com.mwbm.clearlist.core.network.AskClient
import com.mwbm.clearlist.core.network.AskClients
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.RecipePage
import com.mwbm.clearlist.core.network.RedactPlan
import com.mwbm.clearlist.feature.receipts.BarcodeFinder
import com.mwbm.clearlist.feature.receipts.PhotoRedactor
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode
import java.io.IOException
import java.util.Base64
import kotlin.coroutines.EmptyCoroutineContext

/** A recipe from its pictures (API_CONTRACT §21): the pages, the notice, what is sent, and the device when the AI can't. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RecipePicturesViewModelTest : ViewModelTestBase() {
    private var available = true
    private var consent = false
    private var offline = false
    private var refusal: HttpResponse? = null
    private var printed = true
    private var unclear = false
    private var planFails = false
    private var deviceText: String? = "Bean stew\nIngredients\n200 g beans\nMethod\nSimmer."

    /** The ops called, and the last pictures sent. */
    private val ops = mutableListOf<String>()
    private var pictures = listOf<ByteArray>()

    /** How many pages a chosen file holds, by its address. */
    private val fileSizes = mutableMapOf<String, Int>()

    private val notice =
        object : AiScanNoticeStore {
            val records = mutableMapOf<String, AiScanConsent>()

            override fun record(scope: String) = records[scope]

            override fun accept(scope: String) {
                records[scope] = AiScanConsent(true, 1L, AiScanNotice.NOTICE_VERSION)
            }

            override fun forget(scope: String) {
                records -= scope
            }
        }

    private fun answer(body: JsonObject): HttpResponse {
        val op = body.getValue("op").jsonPrimitive.content
        ops += op
        if (offline) throw IOException("offline")
        return when (op) {
            "recipe" ->
                refusal ?: run {
                    pictures = body.getValue("pictures").jsonArray.map { Base64.getDecoder().decode(it.jsonPrimitive.content) }
                    HttpResponse(
                        200,
                        """{"v":1,"recipe":{"title":"Leek pie","title_printed":$printed,"servings":2,"prep_minutes":15,
                        "cook_minutes":40,"ingredients":["2 leeks"],"steps":["Fry."],"unclear":$unclear}}""",
                    )
                }
            else -> HttpResponse(200, """{"v":1,"available":$available,"consent":$consent,"consent_version":1}""")
        }
    }

    /** A page [width] px wide; the text reader finds nothing on one 30 px wide. */
    private fun photo(width: Int = 200): Bitmap = createBitmap(width, 300)

    private suspend fun TestScope.flow(): RecipeImportFlowViewModel {
        val screen = screen()
        val imports =
            RecipeImports(
                { RecipePage.InvalidUrl },
                screen.repository,
                RoomRememberedEmoji(screen.db),
                clock = { now },
                parsing = EmptyCoroutineContext,
            )
        val redactor =
            PhotoRedactor(
                { bitmap ->
                    if (bitmap.width == 30) {
                        emptyList()
                    } else {
                        listOf(OcrFragment("Leeks", 1f, OcrQuad(1.0, 1.0, 20.0, 1.0, 20.0, 10.0, 1.0, 10.0)))
                    }
                },
                BarcodeFinder { emptyList() },
            )
        return RecipeImportFlowViewModel(
            imports,
            { _, _, _ -> InboxSidecar(deviceText) },
            ApplicationProvider.getApplicationContext(),
            { uri, max, page ->
                val size = fileSizes[uri.toString()] ?: 1
                repeat(minOf(size, max)) { page(photo()) }
                size
            },
            redactor,
            PhotoRedaction { if (planFails) throw IOException("no plan") else RedactPlan(1, emptyList(), "0".repeat(32)) },
            AskClients { AskClient { body, _ -> answer(body) } },
            screen.auth,
            notice,
        )
    }

    private suspend fun RecipeImportFlowViewModel.settled(): ImportState = state.first { !it.adding && !it.working }

    private suspend fun TestScope.ready(vararg widths: Int): RecipeImportFlowViewModel {
        val vm = flow()
        vm.opened()
        for (width in widths) {
            vm.addPhoto(photo(width))
            vm.settled()
        }
        return vm
    }

    private suspend fun RecipeImportFlowViewModel.readAndContinue(): ImportState {
        read()
        val first = state.first { it.noticePending || (!it.working && (it.draft != null || it.unreadable)) }
        if (first.noticePending) continueNotice()
        return settled()
    }

    @Test
    fun `pages are added in order, moved, removed and stop at six`() =
        runTest {
            val vm = flow()
            fileSizes["file://a.pdf"] = 4
            vm.addFiles(listOf(Uri.parse("file://a.pdf")))
            assertEquals(4, vm.settled().pictures.size)
            assertFalse(vm.settled().dropped)

            vm.addFiles(listOf(Uri.parse("file://b.jpg"), Uri.parse("file://c.jpg"), Uri.parse("file://d.jpg")))
            val full = vm.settled()
            assertEquals(6, full.pictures.size)
            assertTrue(full.dropped)

            vm.move(0, 2)
            assertEquals(
                full.pictures[0].id,
                vm.state.value.pictures[2]
                    .id,
            )
            vm.remove(full.pictures[0].id)
            assertEquals(5, vm.state.value.pictures.size)
            assertFalse(vm.state.value.dropped)

            fileSizes["file://broken"] = 0
            vm.addFiles(listOf(Uri.parse("file://broken")))
            assertTrue(vm.settled().unreadable)

            vm.reset()
            assertTrue(
                vm.state.value.pictures
                    .isEmpty(),
            )
        }

    @Test
    fun `a page is at most 2000 px on its longest side`() =
        runTest {
            val vm = flow()
            vm.addPhoto(createBitmap(3000, 4000))
            val page = vm.settled().pictures.single()
            val bitmap = checkNotNull(page.bitmap())
            assertEquals(1500 to 2000, bitmap.width to bitmap.height)
        }

    @Test
    fun `the first reading waits for the notice, then agrees and sends every page with text`() =
        runTest {
            val vm = ready(200, 30, 210)
            vm.read()
            vm.state.first { it.noticePending }
            assertFalse("recipe_consent" in ops)

            vm.continueNotice()
            val state = vm.settled()
            assertEquals(listOf("recipe_status", "recipe_status", "recipe_consent", "recipe"), ops)
            assertEquals("the page with no text is left out", 2, pictures.size)
            assertTrue(pictures.all { it.size <= RecipeImportFlowViewModel.MAX_PICTURE_BYTES })
            val draft = checkNotNull(state.draft)
            assertEquals("Leek pie", draft.form.title)
            assertEquals("2", draft.form.servings)
            assertEquals("15", draft.form.prepMinutes)
            assertEquals("40", draft.form.cookMinutes)
            assertEquals(listOf("2 leeks"), draft.form.ingredients.map { it.text })
            assertEquals(listOf("Fry."), draft.form.steps.map { it.text })
            assertEquals(false, draft.base.source.typed)
            assertEquals(RecipeNote.Ai(suggestedName = false, unclear = false), draft.note)

            // The editor closed: the pages stay, and the account has continued.
            vm.closeDraft()
            assertNull(vm.state.value.draft)
            assertEquals(3, vm.state.value.pictures.size)
            consent = true
            printed = false
            unclear = true
            ops.clear()
            vm.read()
            assertEquals(RecipeNote.Ai(suggestedName = true, unclear = true), vm.settled().draft?.note)
            assertEquals(listOf("recipe_status", "recipe"), ops)
        }

    @Test
    fun `Use On-Device sends nothing and says nothing`() =
        runTest {
            val vm = ready(200)
            vm.read()
            vm.state.first { it.noticePending }
            vm.useOnDevice()
            val draft = checkNotNull(vm.settled().draft)
            assertNull(draft.note)
            assertEquals("Bean stew", draft.form.title)
            assertEquals(listOf("recipe_status"), ops)
            assertTrue(notice.records.isEmpty())
        }

    @Test
    fun `without the AI the device reads every page`() =
        runTest {
            available = false
            val vm = ready(200, 210)
            vm.read()
            val draft = checkNotNull(vm.settled().draft)
            assertNull(draft.note)
            assertEquals(listOf("recipe_status"), ops)
            assertFalse(vm.state.value.noticePending)
        }

    @Test
    fun `a refusal, a lost connection or a page that can't be hidden falls back with its line`() =
        runTest {
            val vm = ready(200)

            suspend fun note(): RecipeNote? {
                val note = vm.readAndContinue().draft?.note
                vm.closeDraft()
                return note
            }
            refusal = HttpResponse(429, """{"code":"limit_reached"}""")
            assertEquals(RecipeNote.LimitReached, note())
            refusal = HttpResponse(503, """{"code":"paused"}""")
            assertEquals(RecipeNote.Failed, note())
            refusal = null
            offline = true
            assertEquals(RecipeNote.Offline, note())
            offline = false
            planFails = true
            ops.clear()
            assertEquals(RecipeNote.Failed, note())
            assertFalse("nothing is sent", "recipe" in ops)
        }

    @Test
    fun `pages with no text send nothing, and say nothing was read`() =
        runTest {
            val vm = ready(30, 30)
            val state = vm.readAndContinue()
            assertTrue(state.unreadable)
            assertNull(state.draft)
            assertFalse("recipe" in ops)

            deviceText = null
            available = false
            vm.reset()
            vm.opened()
            vm.addPhoto(photo())
            vm.settled()
            vm.read()
            assertTrue(vm.settled().unreadable)
        }
}
