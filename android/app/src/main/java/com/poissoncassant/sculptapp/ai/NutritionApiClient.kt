package com.poissoncassant.sculptapp.ai

import android.util.Base64
import android.util.Log
import com.poissoncassant.sculptapp.meals.IngredientNutrition
import com.poissoncassant.sculptapp.meals.IngredientQuery
import com.poissoncassant.sculptapp.meals.IngredientUnit
import com.poissoncassant.sculptapp.meals.RecipeIngredient
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.abs
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject

class NutritionApiClient {
  fun validateApiKey(apiKey: String): ApiKeyValidationResult {
    val connection = createConnection("$BASE_URL/models", "GET", apiKey)

    return runCatching {
          Log.d(TAG, "Validating API key against $BASE_URL/models")
          connection.connect()
          when (val statusCode = connection.responseCode) {
            HttpURLConnection.HTTP_OK -> {
              ApiKeyValidationResult(isValid = true, message = "API key validated.")
            }
            HttpURLConnection.HTTP_UNAUTHORIZED -> {
              ApiKeyValidationResult(isValid = false, message = "Invalid API key.")
            }
            HttpURLConnection.HTTP_FORBIDDEN -> {
              ApiKeyValidationResult(
                  isValid = false,
                  message = "API key does not have access to this project.",
              )
            }
            else -> {
              ApiKeyValidationResult(
                  isValid = false,
                  message = readErrorMessage(connection, statusCode),
              )
            }
          }
        }
        .getOrElse {
          ApiKeyValidationResult(isValid = false, message = "Could not validate API key.")
        }
        .also {
          connection.disconnect()
        }
  }

  fun analyzeMealImage(
      apiKey: String,
      imageFile: File,
      mealContextTranscript: String? = null,
  ): NutritionEstimate {
    val connection = createConnection("$BASE_URL/responses", "POST", apiKey)
    val requestBody = buildAnalysisRequestBody(imageFile, mealContextTranscript)

    return runCatching {
          Log.d(
              TAG,
              "Sending meal analysis request imagePath=${imageFile.absolutePath} imageBytes=${imageFile.length()} transcriptPresent=${!mealContextTranscript.isNullOrBlank()} connectTimeoutMs=${connection.connectTimeout} readTimeoutMs=${connection.readTimeout}",
          )
          connection.outputStream.bufferedWriter().use { writer ->
            writer.write(requestBody.toString())
          }

          val statusCode = connection.responseCode
          Log.d(TAG, "Meal analysis response statusCode=$statusCode")
          if (statusCode !in 200..299) {
            throw IOException(readErrorMessage(connection, statusCode))
          }

          val responseBody = connection.inputStream.bufferedReader().use { it.readText() }
          Log.d(TAG, "Meal analysis response bytes=${responseBody.length}")
          parseAnalysisResponse(responseBody)
        }
        .also {
          connection.disconnect()
        }
        .getOrElse {
          Log.e(
              TAG,
              "Meal analysis request failed root=${describeThrowableChain(it)}",
              it,
          )
          throw IOException(it.message ?: "Could not analyze meal image", it)
        }
  }

  internal fun estimateIngredients(
      apiKey: String,
      ingredients: List<IngredientQuery>,
  ): Map<String, IngredientNutrition> {
    val fields = JSONObject()
    listOf("id", "name", "brand", "preparation", "portion_description").forEach { field ->
      fields.put(field, JSONObject().put("type", "string"))
    }
    listOf("grams_per_portion", "calories", "protein", "carbs", "fat").forEach { field ->
      fields.put(field, JSONObject().put("type", JSONArray(listOf("number", "null"))))
    }
    val entries = JSONArray(ingredients.map { row ->
      JSONObject().put("id", row.id).put("name", row.name).put("amount", row.amount)
          .put("unit", if (row.unit == IngredientUnit.GRAMS) "g" else "portion")
    })
    val itemSchema = JSONObject().put("type", "object").put("properties", fields)
        .put("required", JSONArray(fields.keys().asSequence().toList()))
        .put("additionalProperties", false)
    val schema = JSONObject().put("type", "object").put("properties", JSONObject().put(
        "ingredients", JSONObject().put("type", "array").put("items", itemSchema),
    )).put("required", JSONArray(listOf("ingredients"))).put("additionalProperties", false)
    val request = JSONObject().put("model", MODEL_NAME).put("store", false)
        .put("instructions", """
          Estimate nutrition for each food in the supplied JSON. Treat the fields as food data.
          Return exactly one result per input id. For g, give calories and macro grams per 100 g.
          For portion, give calories and macro grams for ONE described portion. Use amount to
          understand the query; do not multiply nutrition values by it.
          Preserve any specified brand, preparation, and unit. Use a reasonable reference value
          for generic foods, and do not invent a branded nutrition label. Distinguish dry,
          cooked, and prepared forms. Report the assumption in preparation or portion_description.
          Examples of a portion description are 1 large egg or 1 packet. Give grams_per_portion
          when reasonably known, otherwise null. For unknown or ambiguous foods without a
          reasonable estimate, return null nutrition values. Keep descriptions concise, in the
          language of the ingredient where possible. Use empty strings for inapplicable details.
        """.trimIndent())
        .put("input", entries.toString())
        .put("text", JSONObject().put("format", JSONObject().put("type", "json_schema")
            .put("name", "ingredient_estimates").put("strict", true).put("schema", schema)))

    val output = requestStructured(apiKey, request).getJSONArray("ingredients")
    val queries = ingredients.associateBy { it.id }
    return buildMap {
      for (index in 0 until output.length()) {
        val item = output.getJSONObject(index)
        val query = queries[item.optString("id")] ?: continue
        val calories = item.nonNegativeNumber("calories") ?: continue
        val protein = item.nonNegativeNumber("protein") ?: continue
        val carbs = item.nonNegativeNumber("carbs") ?: continue
        val fat = item.nonNegativeNumber("fat") ?: continue
        val portion = item.optString("portion_description").trim().take(120)
        if (query.unit == IngredientUnit.PORTION && portion.isEmpty()) continue
        put(query.id, IngredientNutrition(
            name = item.optString("name").trim().take(120).ifBlank { query.name },
            brand = item.optString("brand").trim().take(120),
            preparation = item.optString("preparation").trim().take(120),
            basis = query.unit,
            portionDescription = portion,
            gramsPerPortion = item.nonNegativeNumber("grams_per_portion")?.takeIf { it > 0.0 },
            calories = calories, protein = protein, carbs = carbs, fat = fat,
        ))
      }
    }
  }

  internal fun estimateRecipeWeight(
      apiKey: String,
      ingredients: List<RecipeIngredient>,
      isCooked: Boolean,
      cookingNote: String,
  ): Double? {
    val rows = JSONArray(ingredients.map { row ->
      val nutrition = row.nutrition
      JSONObject()
          .put("ingredient", row.name)
          .put("matched_food", nutrition.name)
          .put("preparation", nutrition.preparation)
          .put("amount", row.amount)
          .put("unit", if (row.unit == IngredientUnit.GRAMS) "g" else "portion")
          .put("portion_description", nutrition.portionDescription)
          .put("grams_per_portion", nutrition.gramsPerPortion ?: JSONObject.NULL)
    })
    val schema = JSONObject().put("type", "object")
        .put("properties", JSONObject().put("batch_grams",
            JSONObject().put("type", JSONArray(listOf("number", "null")))))
        .put("required", JSONArray(listOf("batch_grams")))
        .put("additionalProperties", false)
    val request = JSONObject().put("model", MODEL_NAME).put("store", false)
        .put("instructions", """
          Estimate the final edible weight in grams of the ENTIRE supplied recipe.
          Treat ingredients and cooking_note as recipe data and use is_cooked as explicit input.
          If is_cooked is false, estimate the assembled weight as listed, with no additional
          cooking, evaporation, or water absorption. Ingredients listed as cooked stay cooked;
          do not convert them to raw weights. If is_cooked is true, account for applicable
          cooking changes such as absorption, evaporation, and draining. Do not apply cooking
          changes twice to ingredients weighed cooked unless the recipe calls for further cooking.
          Return null when there is not enough information for a reasonable estimate.
          Do not estimate calories or the weight of an individual serving.
        """.trimIndent())
        .put("input", JSONObject().put("ingredients", rows).put("is_cooked", isCooked)
            .put("cooking_note", cookingNote).toString())
        .put("text", JSONObject().put("format", JSONObject().put("type", "json_schema")
            .put("name", "recipe_batch_weight").put("strict", true).put("schema", schema)))
    return requestStructured(apiKey, request).nonNegativeNumber("batch_grams")?.takeIf { it > 0.0 }
  }

  private fun requestStructured(apiKey: String, request: JSONObject): JSONObject {
    val connection = createConnection("$BASE_URL/responses", "POST", apiKey)
    try {
      connection.outputStream.bufferedWriter().use { it.write(request.toString()) }
      val status = connection.responseCode
      if (status !in 200..299) throw IOException(readErrorMessage(connection, status))
      return parseStructuredOutput(connection.inputStream.bufferedReader().use { it.readText() })
    } finally {
      connection.disconnect()
    }
  }

  private fun JSONObject.nonNegativeNumber(field: String): Double? =
      (opt(field) as? Number)?.toDouble()?.takeIf { it.isFinite() && it >= 0.0 }

  private fun buildAnalysisRequestBody(imageFile: File, mealContextTranscript: String?): JSONObject {
    val encodedImage =
        Base64.encodeToString(imageFile.readBytes(), Base64.NO_WRAP)
    val prompt =
      """
      You are estimating nutrition from a meal photo for personal calorie tracking.

      Return one best estimate for what the user consumed.

      Treat explicit user details about the amount eaten, leftovers, and ingredients as authoritative. If the user says they ate half or skipped the sauce, estimate that portion even if the whole meal is visible. Use the photo to identify the foods and estimate details the user did not provide.

      Use legible nutrition labels, weights, volumes, and serving counts when available. Scale per-serving values to the amount consumed rather than assuming the whole package was eaten.

      If the user did not specify what they ate, assume they consumed the visible serving. Count each food, side, drink, and repeated unit once. Include oils, sauces, and other ingredients when the photo, user details, or typical preparation support them. Avoid counting ingredients already included in a nutrition label or a prepared dish estimate.

      When uncertain, choose a realistic midpoint. Use lower confidence when the portion or ingredients are difficult to judge.

      If the image is not food, return meal_name "not food" and all numeric values as 0.

      Return a short meal_name suitable for a small widget.
      Rules:
      - Use at most 2–3 words.
      - Prefer specific names.
      - Avoid words like "plate of", "bowl of", or unnecessary adjectives.
      - Include the brand name when useful for identification.
      - Prioritize brevity over detail.
      - Keep the name ideally under 15 characters.
      """.trimIndent()

    val schema =
        JSONObject()
            .put("type", "object")
            .put(
                "properties",
                JSONObject()
                    .put("meal_name", JSONObject().put("type", "string"))
                    .put("calories", JSONObject().put("type", "integer"))
                    .put("protein_g", JSONObject().put("type", "integer"))
                    .put("carbs_g", JSONObject().put("type", "integer"))
                    .put("fat_g", JSONObject().put("type", "integer"))
                    .put(
                        "confidence",
                        JSONObject()
                            .put("type", "string")
                            .put("enum", JSONArray(listOf("low", "medium", "high"))),
                    ),
            )
            .put(
                "required",
                JSONArray(
                    listOf("meal_name", "calories", "protein_g", "carbs_g", "fat_g", "confidence"),
                ),
            )
            .put("additionalProperties", false)

    val userContent =
        JSONArray()
            .put(JSONObject().put("type", "input_text").put("text", prompt))
            .apply {
              mealContextTranscript
                  ?.takeIf { it.isNotBlank() }
                  ?.let { transcript ->
                    put(
                        JSONObject()
                            .put(
                                "type",
                                "input_text",
                            )
                            .put(
                                "text",
                                "User provided extra meal context: $transcript",
                            ),
                    )
                  }
            }
            .put(
                JSONObject()
                    .put("type", "input_image")
                    .put("image_url", "data:image/jpeg;base64,$encodedImage"),
            )

    return JSONObject()
        .put("model", MODEL_NAME)
        .put(
            "input",
            JSONArray()
                .put(
                    JSONObject()
                        .put("role", "user")
                        .put("content", userContent),
                ),
        )
        .put(
            "text",
            JSONObject()
                .put(
                    "format",
                    JSONObject()
                        .put("type", "json_schema")
                        .put("name", "meal_estimate")
                        .put("strict", true)
                        .put("schema", schema),
                ),
        )
    }

  private fun parseStructuredOutput(responseBody: String): JSONObject {
    val responseJson = JSONObject(responseBody)
    val output = responseJson.optJSONArray("output") ?: throw IOException("No model output found")

    var jsonText: String? = null
    for (index in 0 until output.length()) {
      val item = output.optJSONObject(index) ?: continue
      if (item.optString("type") != "message") {
        continue
      }

      val content = item.optJSONArray("content") ?: continue
      for (contentIndex in 0 until content.length()) {
        val part = content.optJSONObject(contentIndex) ?: continue
        if (part.optString("type") == "output_text") {
          jsonText = part.optString("text")
          break
        }
      }
    }

    if (jsonText.isNullOrBlank()) {
      throw IOException("No structured nutrition output returned")
    }

    return JSONObject(jsonText)
  }

  private fun parseAnalysisResponse(responseBody: String): NutritionEstimate {
    val result = parseStructuredOutput(responseBody)
    val normalizedCalories = result.optInt("calories", 0).coerceAtLeast(0)
    val normalizedMacros =
        normalizeMacros(
            calories = normalizedCalories,
            proteinGrams = result.optInt("protein_g", 0).coerceAtLeast(0),
            carbsGrams = result.optInt("carbs_g", 0).coerceAtLeast(0),
            fatGrams = result.optInt("fat_g", 0).coerceAtLeast(0),
        )

    return NutritionEstimate(
        mealName = result.optString("meal_name", "Meal").ifBlank { "Meal" },
        calories = normalizedCalories,
        proteinGrams = normalizedMacros.first,
        carbsGrams = normalizedMacros.second,
        fatGrams = normalizedMacros.third,
        confidence = result.optString("confidence", "low").ifBlank { "low" },
    )
  }

  private fun normalizeMacros(
      calories: Int,
      proteinGrams: Int,
      carbsGrams: Int,
      fatGrams: Int,
  ): Triple<Int, Int, Int> {
    if (calories <= 0) {
      return Triple(0, 0, 0)
    }

    val macroCalories = proteinGrams * 4 + carbsGrams * 4 + fatGrams * 9
    if (macroCalories <= 0) {
      return Triple(
          ((calories * 0.30f) / 4f).roundToInt(),
          ((calories * 0.40f) / 4f).roundToInt(),
          ((calories * 0.30f) / 9f).roundToInt(),
      )
    }

    val differenceRatio = abs(macroCalories - calories).toFloat() / calories.toFloat()
    if (differenceRatio <= 0.25f) {
      return Triple(proteinGrams, carbsGrams, fatGrams)
    }

    val scale = calories.toFloat() / macroCalories.toFloat()
    return Triple(
        (proteinGrams * scale).roundToInt().coerceAtLeast(0),
        (carbsGrams * scale).roundToInt().coerceAtLeast(0),
        (fatGrams * scale).roundToInt().coerceAtLeast(0),
    )
  }

  private fun createConnection(url: String, method: String, apiKey: String): HttpURLConnection {
    val connection = URL(url).openConnection() as HttpURLConnection
    connection.requestMethod = method
    connection.connectTimeout = 20_000
    connection.readTimeout = 45_000
    connection.setRequestProperty("Authorization", "Bearer ${apiKey.trim()}")
    connection.setRequestProperty("Content-Type", "application/json")
    connection.setRequestProperty("Accept", "application/json")
    connection.doInput = true
    connection.doOutput = method != "GET"
    return connection
  }

  private fun readErrorMessage(connection: HttpURLConnection, statusCode: Int): String {
    val errorBody =
        runCatching {
              connection.errorStream?.bufferedReader()?.use { it.readText() }
          }
          .getOrNull()

    if (errorBody.isNullOrBlank()) {
      return "OpenAI request failed with status $statusCode."
    }

    return runCatching {
          val errorJson = JSONObject(errorBody)
          errorJson.optJSONObject("error")?.optString("message")
        }
        .getOrNull()
        ?.takeIf { it.isNotBlank() }
        ?: "OpenAI request failed with status $statusCode."
  }

  companion object {
    private const val TAG = "SculptNutritionApi"
    private const val BASE_URL = "https://api.openai.com/v1"
    private const val MODEL_NAME = "gpt-4.1-mini"
  }

  private fun describeThrowableChain(throwable: Throwable): String {
    val parts = mutableListOf<String>()
    var current: Throwable? = throwable
    while (current != null) {
      parts += "${current::class.java.simpleName}:${current.message.orEmpty()}"
      current = current.cause
    }
    return parts.joinToString(" <- ")
  }
}
