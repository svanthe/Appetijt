package com.svantheemsche.appetijt.data.local.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.svantheemsche.appetijt.data.local.entity.MealEntryEntity
import com.svantheemsche.appetijt.data.local.entity.RecipeMetadataEntity
import kotlinx.coroutines.flow.Flow
import java.time.LocalDate

@Dao
interface MealEntryDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMealEntry(entry: MealEntryEntity)

    @Query("SELECT * FROM meal_plan WHERE date = :date")
    fun getEntriesForDate(date: LocalDate): Flow<List<MealEntryEntity>>

    // Metadata-only day listing; ingredient payloads are hydrated separately with a
    // bounded query so every scheduled recipe stays visible without loading all rows.
    @Query("""
        SELECT recipes.id AS id, recipes.url AS url, recipes.title AS title,
               recipes.imageUrl AS imageUrl, recipes.sourceApp AS sourceApp,
               CASE WHEN REPLACE(REPLACE(REPLACE(REPLACE(recipes.ingredients,
                   ' ', ''), CHAR(9), ''), CHAR(10), ''), CHAR(13), '')
                   NOT IN ('', '[]') THEN 1 ELSE 0 END AS hasIngredients
        FROM recipes
        INNER JOIN meal_plan ON recipes.id = meal_plan.recipeId
        WHERE meal_plan.date = :date
        ORDER BY meal_plan.id ASC
    """)
    fun getRecipesForDate(date: LocalDate): Flow<List<RecipeMetadataEntity>>

    @Delete
    suspend fun deleteMealEntry(entry: MealEntryEntity)
    
    @Query("DELETE FROM meal_plan WHERE date = :date AND recipeId = :recipeId")
    suspend fun deleteMealEntry(date: LocalDate, recipeId: Long)

    @Query("UPDATE meal_plan SET date = :toDate WHERE date = :fromDate AND recipeId = :recipeId")
    suspend fun updateMealEntryDate(recipeId: Long, fromDate: LocalDate, toDate: LocalDate): Int

    @Query(
        "SELECT EXISTS(SELECT 1 FROM meal_plan " +
            "INNER JOIN recipes ON recipes.id = meal_plan.recipeId " +
            "WHERE meal_plan.date = :date AND recipes.url = :url)"
    )
    suspend fun hasRecipeUrlOnDate(url: String, date: LocalDate): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM meal_plan WHERE date = :date)")
    fun hasEntriesForDate(date: LocalDate): Flow<Boolean>

    @Query("SELECT EXISTS(SELECT 1 FROM meal_plan WHERE date = :date AND recipeId = :recipeId)")
    suspend fun recipeExistsOnDate(recipeId: Long, date: LocalDate): Boolean
}
