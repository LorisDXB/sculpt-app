package com.poissoncassant.sculptapp.meals

import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject

internal enum class RecipePortionUnit { COOKED_GRAMS, SERVINGS }

internal data class RecipeBatch(
    val unit: RecipePortionUnit,
    val amount: Double,
) {
  fun fraction(eaten: Double): Double? =
      if (eaten.isFinite() && eaten > 0.0 && eaten <= amount && amount.isFinite()) {
        eaten / amount
      } else {
        null
      }
}

internal data class CookedYield(val grams: Double, val note: String, val isCooked: Boolean)

internal data class SavedMeal(
    val id: String,
    val name: String,
    val calories: Int,
    val proteinGrams: Int,
    val carbsGrams: Int,
    val fatGrams: Int,
    val ingredients: List<RecipeIngredient> = emptyList(),
    val batch: RecipeBatch? = null,
    val cookedYield: CookedYield? = null,
    val isCooked: Boolean = false,
    val cookingNote: String = "",
) {
  fun preferredPortionUnit(): RecipePortionUnit =
      batch?.unit ?: if (cookedYield != null) RecipePortionUnit.COOKED_GRAMS else RecipePortionUnit.SERVINGS

  fun loggingBatch(unit: RecipePortionUnit): RecipeBatch? = when (unit) {
    RecipePortionUnit.COOKED_GRAMS ->
      cookedYield?.let { RecipeBatch(unit, it.grams) } ?: batch?.takeIf { it.unit == unit }
    RecipePortionUnit.SERVINGS ->
      batch?.takeIf { it.unit == unit } ?: RecipeBatch(unit, 1.0)
  }

  fun forLogging(eaten: Double?, unit: RecipePortionUnit = preferredPortionUnit()): SavedMeal? {
    if (eaten == null) return this
    val ratio = loggingBatch(unit)?.fraction(eaten) ?: return null
    val totals = if (ingredients.isEmpty()) {
      doubleArrayOf(calories.toDouble(), proteinGrams.toDouble(), carbsGrams.toDouble(), fatGrams.toDouble())
    } else {
      RecipeIngredient.totals(ingredients)
    }
    return copy(
        calories = (totals[0] * ratio).roundToInt(),
        proteinGrams = (totals[1] * ratio).roundToInt(),
        carbsGrams = (totals[2] * ratio).roundToInt(),
        fatGrams = (totals[3] * ratio).roundToInt(),
    )
  }

  fun toJson(): JSONObject = JSONObject()
      .put("id", id)
      .put("name", name)
      .put("calories", calories)
      .put("proteinGrams", proteinGrams)
      .put("carbsGrams", carbsGrams)
      .put("fatGrams", fatGrams)
      .put("isCooked", isCooked)
      .put("cookingNote", cookingNote)
      .put("ingredients", JSONArray(ingredients.map { it.toJson() }))
      .put("batch", batch?.let {
        JSONObject().put("unit", it.unit.name).put("amount", it.amount)
      })
      .put("cookedYield", cookedYield?.let {
        JSONObject().put("grams", it.grams).put("note", it.note)
      })

  companion object {
    fun fromJson(entry: JSONObject): SavedMeal {
      val weight = entry.optJSONObject("cookedYield")
      val isCooked = entry.optBoolean("isCooked", weight != null)
      return SavedMeal(
          id = entry.getString("id"),
          name = entry.getString("name"),
          calories = entry.getInt("calories"),
          proteinGrams = entry.getInt("proteinGrams"),
          carbsGrams = entry.getInt("carbsGrams"),
          fatGrams = entry.getInt("fatGrams"),
          ingredients = RecipeIngredient.readList(entry.optJSONArray("ingredients")),
          batch = entry.optJSONObject("batch")?.let {
            RecipeBatch(RecipePortionUnit.valueOf(it.getString("unit")), it.getDouble("amount"))
          },
          cookedYield = weight?.let { CookedYield(it.getDouble("grams"), it.optString("note"), isCooked) },
          isCooked = isCooked,
          cookingNote = entry.optString("cookingNote", weight?.optString("note").orEmpty()),
      )
    }
  }
}
