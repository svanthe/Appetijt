package com.svantheemsche.appetijt.data.local.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.svantheemsche.appetijt.data.local.entity.MealEntryEntity
import com.svantheemsche.appetijt.data.local.entity.RecipeEntity
import kotlinx.coroutines.flow.Flow
import java.time.LocalDate

@Dao
interface MealEntryDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMealEntry(entry: MealEntryEntity)

    @Query("SELECT * FROM meal_plan WHERE date = :date")
    fun getEntriesForDate(date: LocalDate): Flow<List<MealEntryEntity>>

    @Query("""
        SELECT recipes.* FROM recipes 
        INNER JOIN meal_plan ON recipes.id = meal_plan.recipeId 
        WHERE meal_plan.date = :date
    """)
    fun getRecipesForDate(date: LocalDate): Flow<List<RecipeEntity>>

    @Delete
    suspend fun deleteMealEntry(entry: MealEntryEntity)
    
    @Query("DELETE FROM meal_plan WHERE date = :date AND recipeId = :recipeId")
    suspend fun deleteMealEntry(date: LocalDate, recipeId: Long)

    @Query("UPDATE meal_plan SET date = :toDate WHERE date = :fromDate AND recipeId = :recipeId")
    suspend fun updateMealEntryDate(recipeId: Long, fromDate: LocalDate, toDate: LocalDate): Int

    @Query("SELECT EXISTS(SELECT 1 FROM meal_plan WHERE date = :date)")
    fun hasEntriesForDate(date: LocalDate): Flow<Boolean>

    @Query("SELECT EXISTS(SELECT 1 FROM meal_plan WHERE date = :date AND recipeId = :recipeId)")
    suspend fun recipeExistsOnDate(recipeId: Long, date: LocalDate): Boolean
}
