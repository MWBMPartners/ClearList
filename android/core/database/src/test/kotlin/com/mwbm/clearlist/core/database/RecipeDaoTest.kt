package com.mwbm.clearlist.core.database

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cash.turbine.test
import com.mwbm.clearlist.core.database.Fixtures.ACCOUNT_A
import com.mwbm.clearlist.core.database.Fixtures.ACCOUNT_B
import com.mwbm.clearlist.core.database.Fixtures.T0
import com.mwbm.clearlist.core.database.Fixtures.UNICODE_NAME
import com.mwbm.clearlist.core.database.Fixtures.bareList
import com.mwbm.clearlist.core.database.Fixtures.fullList
import com.mwbm.clearlist.core.database.Fixtures.id
import com.mwbm.clearlist.core.database.entity.ClearListEntity.Companion.PERSONAL_SCOPE
import com.mwbm.clearlist.core.database.entity.RecipeEntity
import com.mwbm.clearlist.core.database.entity.toEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RecipeDaoTest : DatabaseTest() {
    private val recipes get() = db.recipeDao()

    private val full =
        RecipeEntity(
            id = id(30),
            name = UNICODE_NAME,
            sourceURL = "https://example.com/recettes/crème-brûlée?x=1&y=2",
            imageURL = "https://example.com/img.jpg",
            servings = "4–6",
            prepTime = "PT15M",
            cookTime = "PT1H",
            ingredientsJSON = """["200 g sugar","3 œufs 🥚"]""",
            instructionsJSON = """["Mix.","Bake."]""",
            createdAt = T0,
            updatedAt = T0.plusNanos(9),
            listAccountScope = ACCOUNT_A,
            listId = id(1),
        )

    @Test
    fun `a recipe keeps every field, and a standalone one its empty fields`() =
        runTest {
            db.clearListDao().upsert(fullList(id(1), ACCOUNT_A).toEntity())
            val standalone = RecipeEntity(id = id(31), createdAt = T0, updatedAt = T0)
            recipes.upsert(full)
            recipes.upsert(standalone)

            assertEquals(full, recipes.recipe(full.id))
            assertEquals(standalone, recipes.recipe(standalone.id))
        }

    @Test
    fun `a recipe can only point at a stored list`() =
        runTest {
            val failure = failureOf { recipes.upsert(full) }

            assertTrue(failure?.message.orEmpty(), failure?.message.orEmpty().contains("FOREIGN KEY"))
        }

    @Test
    fun `a list's recipes can move to its re-keyed copy before the old list is deleted`() =
        runTest {
            db.clearListDao().upsert(fullList(id(1), ACCOUNT_A).toEntity())
            db.clearListDao().upsert(bareList(id(2)).toEntity())
            recipes.upsert(full)

            recipes.observeRecipes(PERSONAL_SCOPE, id(2)).test {
                assertEquals(emptyList<RecipeEntity>(), awaitItem())
                assertEquals(1, recipes.moveRecipes(ACCOUNT_A, id(1), PERSONAL_SCOPE, id(2)))
                assertEquals(listOf(full.id), awaitItem().map { it.id })
            }
            db.clearListDao().delete(ACCOUNT_A, id(1))

            assertEquals(id(2), recipes.recipe(full.id)?.listId)
            assertEquals(1, recipes.delete(full.id))
            assertNull(recipes.recipe(full.id))
        }

    @Test
    fun `the library keeps a recipe when its list is deleted, and V1 doesn't`() =
        runTest {
            db.clearListDao().upsert(fullList(id(1), ACCOUNT_A).toEntity())
            db.clearListDao().upsert(bareList(id(2)).toEntity())
            val structured = full.copy(documentJSON = "{}", sharedRevision = 3)
            val v1 = full.copy(id = id(32), listAccountScope = PERSONAL_SCOPE, listId = id(2))
            recipes.upsert(structured)
            recipes.upsert(v1)
            db.clearListDao().delete(PERSONAL_SCOPE, id(2))
            assertNull(recipes.recipe(v1.id))

            val library = RoomRecipeStore(db)
            assertEquals(1, library.adopt(ACCOUNT_A))
            assertEquals(0, library.adopt(ACCOUNT_A))
            val adopted = structured.copy(listAccountScope = null, listId = null)
            assertEquals(adopted, recipes.recipe(structured.id))
            db.clearListDao().delete(ACCOUNT_A, id(1))
            assertEquals(adopted, recipes.recipe(structured.id))

            // Saved again from the library, it keeps every field and stays on no list.
            library.save(library.recipe(structured.id)!!)
            assertEquals(adopted, recipes.recipe(structured.id))
        }

    @Test
    fun `another account's recipe stays on its list and out of the library`() =
        runTest {
            db.clearListDao().upsert(fullList(id(1), ACCOUNT_B).toEntity())
            val theirs = full.copy(listAccountScope = ACCOUNT_B)
            recipes.upsert(theirs)

            assertEquals(0, RoomRecipeStore(db).adopt(ACCOUNT_A))
            assertEquals(theirs, recipes.recipe(theirs.id))
            assertEquals(emptyList<Any>(), recipes.observeAll(ACCOUNT_A).first())
            assertEquals(1, RoomRecipeStore(db).adopt(ACCOUNT_B))
        }
}
