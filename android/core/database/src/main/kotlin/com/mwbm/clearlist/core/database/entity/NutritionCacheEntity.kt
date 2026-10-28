package com.mwbm.clearlist.core.database.entity

import androidx.room3.Entity
import androidx.room3.Index
import androidx.room3.PrimaryKey
import com.mwbm.clearlist.core.model.NutriScore
import com.mwbm.clearlist.core.model.NutritionCache
import java.time.Instant
import java.util.UUID

/** Open Food Facts figures for a product key (iOS `NutritionCache`, `ModelsNutritionCache.swift`). Device-only. */
@Entity(tableName = "nutrition_cache", indices = [Index("normalizedItemName")])
public data class NutritionCacheEntity(
    @PrimaryKey val id: UUID = UUID.randomUUID(),
    val normalizedItemName: String = "",
    val barcode: String? = null,
    val caloriesPer100g: Double? = null,
    val proteinPer100g: Double? = null,
    val fatPer100g: Double? = null,
    val saturatedFatPer100g: Double? = null,
    val carbsPer100g: Double? = null,
    val sugarsPer100g: Double? = null,
    val fiberPer100g: Double? = null,
    val saltPer100g: Double? = null,
    /** [NutriScore] raw value. */
    val nutriScoreRaw: String = NutriScore.UNKNOWN.raw,
    val novaGroup: Int? = null,
    val productName: String? = null,
    val brandName: String? = null,
    val fetchedAt: Instant = Instant.now(),
    val isEmptyResult: Boolean = false,
)

/** An unknown grade reads as unknown (iOS `NutriScore(rawValue:) ?? .unknown`). */
public fun NutritionCacheEntity.toDomain(): NutritionCache =
    NutritionCache(
        id = id,
        normalizedItemName = normalizedItemName,
        barcode = barcode,
        caloriesPer100g = caloriesPer100g,
        proteinPer100g = proteinPer100g,
        fatPer100g = fatPer100g,
        saturatedFatPer100g = saturatedFatPer100g,
        carbsPer100g = carbsPer100g,
        sugarsPer100g = sugarsPer100g,
        fiberPer100g = fiberPer100g,
        saltPer100g = saltPer100g,
        nutriScore = NutriScore.entries.firstOrNull { it.raw == nutriScoreRaw } ?: NutriScore.UNKNOWN,
        novaGroup = novaGroup,
        productName = productName,
        brandName = brandName,
        fetchedAt = fetchedAt,
        isEmptyResult = isEmptyResult,
    )

public fun NutritionCache.toEntity(): NutritionCacheEntity =
    NutritionCacheEntity(
        id = id,
        normalizedItemName = normalizedItemName,
        barcode = barcode,
        caloriesPer100g = caloriesPer100g,
        proteinPer100g = proteinPer100g,
        fatPer100g = fatPer100g,
        saturatedFatPer100g = saturatedFatPer100g,
        carbsPer100g = carbsPer100g,
        sugarsPer100g = sugarsPer100g,
        fiberPer100g = fiberPer100g,
        saltPer100g = saltPer100g,
        nutriScoreRaw = nutriScore.raw,
        novaGroup = novaGroup,
        productName = productName,
        brandName = brandName,
        fetchedAt = fetchedAt,
        isEmptyResult = isEmptyResult,
    )
