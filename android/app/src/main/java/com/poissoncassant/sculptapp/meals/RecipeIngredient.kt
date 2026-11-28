package com.poissoncassant.sculptapp.meals

import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal const val MAX_RECIPE_INGREDIENTS = 40

internal enum class IngredientUnit {
  GRAMS,
  PORTION,
}

internal data class IngredientNutrition(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val brand: String,
    val preparation: String,
    val basis: IngredientUnit,
    val portionDescription: String,
    val gramsPerPortion: Double?,
    val calories: Double,
    val protein: Double,
    val carbs: Double,
    val fat: Double,
) {
  fun factor(amount: Double, unit: IngredientUnit): Double? = when (basis) {
    IngredientUnit.GRAMS -> when (unit) {
      IngredientUnit.GRAMS -> amount / 100
      IngredientUnit.PORTION -> gramsPerPortion?.let { amount * it / 100 }
    }
    IngredientUnit.PORTION -> when (unit) {
      IngredientUnit.GRAMS -> gramsPerPortion?.let { amount / it }
      IngredientUnit.PORTION -> amount
    }
  }

  fun toJson(): JSONObject = JSONObject()
      .put("id", id)
      .put("name", name)
      .put("brand", brand)
      .put("preparation", preparation)
      .put("basis", basis.name)
      .put("portionDescription", portionDescription)
      .put("gramsPerPortion", gramsPerPortion ?: JSONObject.NULL)
      .put("calories", calories)
      .put("protein", protein)
      .put("carbs", carbs)
      .put("fat", fat)

  companion object {
    fun fromJson(value: JSONObject): IngredientNutrition = IngredientNutrition(
        id = value.getString("id"),
        name = value.getString("name"),
        brand = value.optString("brand"),
        preparation = value.optString("preparation"),
        basis = IngredientUnit.valueOf(value.getString("basis")),
        portionDescription = value.optString("portionDescription"),
        gramsPerPortion = value.optDouble("gramsPerPortion").takeIf { it.isFinite() && it > 0.0 },
        calories = value.getDouble("calories"),
        protein = value.getDouble("protein"),
        carbs = value.getDouble("carbs"),
        fat = value.getDouble("fat"),
    )
  }
}

internal data class IngredientQuery(
    val id: String,
    val name: String,
    val amount: Double,
    val unit: IngredientUnit,
)

internal data class RecipeIngredient(
    val name: String,
    val amount: Double,
    val unit: IngredientUnit,
    val nutrition: IngredientNutrition,
) {
  fun toJson(): JSONObject = JSONObject()
      .put("name", name)
      .put("amount", amount)
      .put("unit", unit.name)
      .put("nutrition", nutrition.toJson())

  companion object {
    fun totals(ingredients: List<RecipeIngredient>): DoubleArray {
      val result = DoubleArray(4)
      ingredients.forEach { row ->
        val factor = requireNotNull(row.nutrition.factor(row.amount, row.unit))
        result[0] += row.nutrition.calories * factor
        result[1] += row.nutrition.protein * factor
        result[2] += row.nutrition.carbs * factor
        result[3] += row.nutrition.fat * factor
      }
      return result
    }

    fun readList(entries: JSONArray?): List<RecipeIngredient> {
      if (entries == null) return emptyList()
      return List(entries.length()) { index ->
        val row = entries.getJSONObject(index)
        RecipeIngredient(
            name = row.getString("name"),
            amount = row.getDouble("amount"),
            unit = IngredientUnit.valueOf(row.getString("unit")),
            nutrition = IngredientNutrition.fromJson(row.getJSONObject("nutrition")),
        )
      }
    }
  }
}

internal fun parseRecipeNumber(text: String): Double? =
    text.trim().map { char ->
      when {
        char == ',' || char == '٫' -> '.'
        char.isDigit() -> char.digitToInt().digitToChar()
        else -> char
      }
    }.joinToString("").toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 }

