package com.poissoncassant.sculptapp.meals

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.UUID
import kotlin.math.roundToInt
import org.json.JSONObject

internal object SculptRecipeFile {
  private const val FORMAT = "sculptrecipe"
  private const val VERSION = 1
  private const val MAX_BYTES = 512 * 1024

  fun encode(meal: SavedMeal): String = JSONObject()
      .put("format", FORMAT)
      .put("version", VERSION)
      .put("recipe", meal.toJson().apply { remove("id") })
      .toString()

  fun decode(input: InputStream): SavedMeal {
    val bytes = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
      val length = input.read(buffer)
      if (length < 0) break
      require(bytes.size() + length <= MAX_BYTES) { "Recipe file is too large" }
      bytes.write(buffer, 0, length)
    }
    val envelope = JSONObject(bytes.toString(Charsets.UTF_8.name()))
    require(envelope.getString("format") == FORMAT && envelope.getDouble("version") == VERSION.toDouble())
    val entry = envelope.getJSONObject("recipe")
    val rows = entry.getJSONArray("ingredients")
    require(rows.length() <= MAX_RECIPE_INGREDIENTS)
    for (key in listOf("calories", "proteinGrams", "carbsGrams", "fatGrams")) {
      val value = entry.getDouble(key)
      require(value in 0.0..Int.MAX_VALUE.toDouble() && value == value.toInt().toDouble())
    }
    val meal = SavedMeal.fromJson(entry.put("id", UUID.randomUUID().toString()))
    val name = meal.name.trim()
    require(name.isNotEmpty() && name.length <= 120 && meal.cookingNote.length <= 240)
    meal.cookedYield?.let { require(it.grams.isFinite() && it.grams > 0.0 && it.note.length <= 240) }
    meal.batch?.let {
      require(it.amount.isFinite() && it.amount > 0.0)
      if (it.unit == RecipePortionUnit.COOKED_GRAMS) require(it.amount == meal.cookedYield?.grams)
    }
    if (meal.ingredients.isEmpty()) {
      require(meal.batch == null && meal.cookedYield == null)
      return meal.copy(name = name)
    }
    val profileIds = mutableMapOf<String, String>()
    val ingredients = meal.ingredients.map { row ->
      val profile = row.nutrition
      require(row.name.isNotBlank() && row.name.length <= 120 && profile.name.isNotBlank())
      require(listOf(profile.name, profile.brand, profile.preparation, profile.portionDescription).all { it.length <= 120 })
      require(profile.basis != IngredientUnit.PORTION || profile.portionDescription.isNotBlank())
      require(row.amount.isFinite() && row.amount > 0.0 && profile.factor(row.amount, row.unit) != null)
      require(listOf(profile.calories, profile.protein, profile.carbs, profile.fat).all { it.isFinite() && it >= 0.0 })
      val localId = profileIds.getOrPut(profile.id) { UUID.randomUUID().toString() }
      row.copy(nutrition = profile.copy(id = localId))
    }
    val totals = RecipeIngredient.totals(ingredients)
    require(totals.all { it in 0.0..Int.MAX_VALUE.toDouble() })
    return meal.copy(
        name = name, ingredients = ingredients, calories = totals[0].roundToInt(),
        proteinGrams = totals[1].roundToInt(), carbsGrams = totals[2].roundToInt(),
        fatGrams = totals[3].roundToInt(),
    )
  }
}
