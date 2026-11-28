package com.poissoncassant.sculptapp.meals

import android.app.AlertDialog
import android.graphics.Rect
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import com.poissoncassant.sculptapp.R
import com.poissoncassant.sculptapp.ai.NutritionApiClient
import com.poissoncassant.sculptapp.config.AppConfigRepository
import java.text.NumberFormat
import java.util.UUID
import kotlin.math.floor
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject

internal class RecipeMealEditor(
    private val activity: SavedMealsActivity,
    private val savedMeal: SavedMeal?,
    validatedIngredients: List<IngredientNutrition>,
    draft: Bundle?,
    private val onActionChanged: (Action) -> Unit,
    private val onSave: (SavedMeal, List<IngredientNutrition>, Double?) -> Unit,
) {
  enum class Action { CALCULATE, CALCULATING, SAVE }

  private data class Suggestion(val label: String, val nutrition: IngredientNutrition) {
    override fun toString(): String = label
  }

  private val rows = mutableListOf<Row>()
  private val suggestions = validatedIngredients.asReversed().map { profile ->
    Suggestion(activity.getString(
        R.string.recipe_suggestion, profileLabel(profile), displayNumber(profile.calories),
    ), profile)
  }
  private var calculating = false
  private val editsServingBatch = savedMeal?.batch?.unit == RecipePortionUnit.SERVINGS
  private var portionUnit = (
      draft?.getString("portionUnit")?.let { RecipePortionUnit.valueOf(it) }
          ?: if (draft == null) savedMeal?.batch?.unit else null
      ).takeUnless { it == RecipePortionUnit.SERVINGS && !editsServingBatch }
  private var estimatedYield: CookedYield? = null
  private var estimatedIngredients = emptyList<RecipeIngredient>()
  private val gramsEaten = textField(R.string.recipe_grams_eaten, 18, numeric = true)
  private val servingsInBatch = textField(R.string.recipe_batch_servings, 18, numeric = true)
  private val cooked = CheckBox(activity).apply { setText(R.string.recipe_cooked) }
  private val cookingNote = textField(R.string.recipe_cooking_note, 240)
  private val cookedWeight = TextView(activity)
  private val portionSummary = TextView(activity).apply {
    setBackgroundResource(R.drawable.capture_status_background)
    setPadding(dp(12), dp(10), dp(12), dp(10))
    setTypeface(typeface, Typeface.BOLD)
  }
  private val mealName = textField(
      if (savedMeal == null) R.string.saved_meals_optional_name else R.string.saved_meals_name, 120,
  )
  private val rowsView = column()
  private val summary = TextView(activity).apply {
    setBackgroundResource(R.drawable.capture_status_background)
    setPadding(dp(12), dp(10), dp(12), dp(10))
    setTypeface(typeface, Typeface.BOLD)
  }
  private val status = TextView(activity).apply {
    visibility = View.GONE
    accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
  }
  val view = ScrollView(activity).apply {
    isFillViewport = true
    addView(column().apply {
      addView(mealName)
      addView(summary)
      addView(rowsView)
      addView(button(R.string.recipe_add_ingredient) { addRow() })
      addView(cooked)
      addView(cookingNote)
      addView(TextView(activity).apply {
        setText(if (savedMeal == null) R.string.recipe_portion_eaten else R.string.recipe_batch_settings)
        setPadding(0, dp(12), 0, 0)
        setTypeface(typeface, Typeface.BOLD)
      })
      addView(portionSelector())
      addView(gramsEaten)
      addView(cookedWeight)
      addView(servingsInBatch)
      addView(portionSummary)
      addView(status)
    })
  }

  init {
    mealName.setText(draft?.getString("name") ?: savedMeal?.name.orEmpty())
    val rowsDraft = draft?.getString("rows")
    if (rowsDraft != null) {
      val entries = JSONArray(rowsDraft)
      for (index in 0 until entries.length()) {
        val row = entries.getJSONObject(index)
        addRow(
            row.getString("name"), row.getString("amount"),
            IngredientUnit.valueOf(row.getString("unit")),
            row.optJSONObject("nutrition")?.let { IngredientNutrition.fromJson(it) },
            row.optBoolean("publish"),
        )
      }
    } else {
      savedMeal?.ingredients?.forEach { row ->
        addRow(row.name, decimal(row.amount), row.unit, row.nutrition)
      }
    }
    if (rows.isEmpty()) addRow()
    gramsEaten.setText(draft?.getString("gramsEaten").orEmpty())
    servingsInBatch.setText(draft?.getString("servingsInBatch") ?: savedMeal?.batch
        ?.takeIf { it.unit == RecipePortionUnit.SERVINGS }?.amount?.let(::decimal).orEmpty())
    cooked.isChecked = draft?.getBoolean("isCooked") ?: savedMeal?.isCooked ?: false
    cookingNote.setText(draft?.getString("cookingNote") ?: savedMeal?.cookingNote.orEmpty())
    estimatedYield = if (draft == null) savedMeal?.cookedYield else {
      draft.getDouble("estimatedGrams").takeIf { it.isFinite() && it > 0.0 }?.let {
        CookedYield(it, currentCookingNote(), cooked.isChecked)
      }
    }
    estimatedIngredients = resolvedRows()
    cooked.setOnCheckedChangeListener { _, _ -> refresh() }
    listOf(gramsEaten, servingsInBatch, cookingNote).forEach { field ->
      field.doAfterTextChanged { refresh() }
    }
    refresh()
  }

  fun draft(): Bundle = Bundle().apply {
    putString("name", mealName.text.toString())
    putString("portionUnit", portionUnit?.name)
    putString("gramsEaten", gramsEaten.text.toString())
    putString("servingsInBatch", servingsInBatch.text.toString())
    putString("cookingNote", cookingNote.text.toString())
    putBoolean("isCooked", cooked.isChecked)
    val ingredients = resolvedRows()
    currentYield(ingredients)?.let { putDouble("estimatedGrams", it.grams) }
    putString("rows", JSONArray(rows.map { row ->
      JSONObject().put("name", row.name.text.toString()).put("amount", row.amount.text.toString())
          .put("unit", row.unit.name).put("nutrition", row.nutrition?.toJson() ?: JSONObject.NULL)
          .put("publish", row.publishNutrition)
    }).toString())
  }

  fun action(ingredients: List<RecipeIngredient> = resolvedRows()): Action = when {
    calculating -> Action.CALCULATING
    isReadyToSave(ingredients) -> Action.SAVE
    else -> Action.CALCULATE
  }

  fun performAction() {
    when (action()) {
      Action.CALCULATE -> calculate()
      Action.CALCULATING -> Unit
      Action.SAVE -> save()
    }
  }

  private fun isReadyToSave(ingredients: List<RecipeIngredient>): Boolean =
      ingredients.size == rows.size &&
          (portionUnit == null || readBatch(currentYield(ingredients)) != null)

  private fun save() {
    val name = mealName.text.toString().trim()
    if (name.isEmpty() && savedMeal != null) {
      mealName.error = activity.getString(R.string.saved_meals_required)
      mealName.requestFocus()
      return
    }
    if (!validateRows()) return
    val ingredients = resolvedRows()
    if (ingredients.size != rows.size) {
      showUnresolvedStatus()
      return
    }
    val totals = RecipeIngredient.totals(ingredients)
    if (totals.any { !it.isFinite() || it > Int.MAX_VALUE }) {
      showStatus(R.string.recipe_total_too_large)
      return
    }
    val cookedEstimate = currentYield(ingredients)
    val batch = readBatch(cookedEstimate)
    val eaten = if (savedMeal == null) readEaten() else null
    if (portionUnit != null && (batch == null ||
        (savedMeal == null && (eaten == null || batch.fraction(eaten) == null)))) {
      when {
        portionUnit == RecipePortionUnit.COOKED_GRAMS && cookedEstimate == null ->
          showStatus(R.string.recipe_cooked_weight_needed)
        batch == null || eaten == null -> showStatus(R.string.recipe_portion_amounts_needed)
        else -> showStatus(R.string.recipe_portion_exceeds_batch)
      }
      return
    }
    val meal = SavedMeal(
        savedMeal?.id ?: UUID.randomUUID().toString(), name, totals[0].roundToInt(),
        totals[1].roundToInt(), totals[2].roundToInt(), totals[3].roundToInt(), ingredients,
        batch, cookedEstimate, cooked.isChecked, currentCookingNote(),
    )
    onSave(meal, rows.filter { it.publishNutrition }.mapNotNull { it.nutrition }, eaten)
  }

  private fun addRow(
      name: String = "",
      amount: String = "",
      unit: IngredientUnit = IngredientUnit.GRAMS,
      nutrition: IngredientNutrition? = null,
      publishNutrition: Boolean = false,
  ) {
    if (rows.size >= MAX_RECIPE_INGREDIENTS) {
      showStatus(R.string.recipe_row_limit)
      return
    }
    val row = Row(name, amount, unit, nutrition, publishNutrition)
    rows.add(row)
    rowsView.addView(row.view, LinearLayout.LayoutParams(-1, -2))
    refresh()
  }

  private fun removeRow(row: Row) {
    rows.remove(row)
    rowsView.removeView(row.view)
    if (rows.isEmpty()) addRow()
    refresh()
  }

  private inner class Row(
      initialName: String,
      initialAmount: String,
      var unit: IngredientUnit,
      var nutrition: IngredientNutrition?,
      var publishNutrition: Boolean,
  ) {
    val id: String = UUID.randomUUID().toString()
    var revision = 0
    private var applyingSuggestion = false
    val name = AutoCompleteTextView(activity).apply {
      setHint(R.string.recipe_ingredient_name)
      isSingleLine = true
      filters = arrayOf(InputFilter.LengthFilter(120))
      threshold = 1
      setAdapter(ArrayAdapter(activity, android.R.layout.simple_dropdown_item_1line, suggestions))
      setText(initialName)
    }
    val amount = textField(R.string.recipe_amount, 18, numeric = true).apply {
      gravity = Gravity.END or Gravity.CENTER_VERTICAL
      setText(initialAmount)
    }
    private val unitButton = Button(activity).apply {
      setAllCaps(false)
      textSize = 12f
      minWidth = 0
      minimumWidth = 0
      setPadding(dp(6), 0, dp(6), 0)
      setBackgroundResource(R.drawable.widget_button_background)
      setOnClickListener {
        unit = if (unit == IngredientUnit.GRAMS) IngredientUnit.PORTION else IngredientUnit.GRAMS
        revision++
        updateUnitLabel()
        refresh()
      }
    }
    private val edit = iconButton(R.drawable.ic_saved_meal_edit, R.string.recipe_edit_values) {
      editNutrition(this)
    }
    private val remove = iconButton(R.drawable.ic_ingredient_delete, R.string.recipe_remove_ingredient) {
      removeRow(this)
    }
    val view: LinearLayout = LinearLayout(activity).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      addView(name, LinearLayout.LayoutParams(0, -2, 1f))
      addView(amount, LinearLayout.LayoutParams(dp(60), -2))
      addView(unitButton, LinearLayout.LayoutParams(-2, dp(36)))
      addView(edit, LinearLayout.LayoutParams(dp(44), dp(48)))
      addView(remove, LinearLayout.LayoutParams(dp(44), dp(48)))
    }

    init {
      updateUnitLabel()
      name.doAfterTextChanged {
        // AutoCompleteTextView replaces the text before it calls its item-click listener.
        if (!applyingSuggestion) {
          revision++
          nutrition = null
          publishNutrition = false
          refresh()
        }
      }
      name.setOnItemClickListener { parent, _, position, _ ->
        val suggestion = parent.getItemAtPosition(position) as Suggestion
        applyingSuggestion = true
        name.setText(suggestion.nutrition.name, false)
        name.setSelection(name.length())
        applyingSuggestion = false
        revision++
        nutrition = suggestion.nutrition
        publishNutrition = false
        refresh()
      }
      amount.doAfterTextChanged { refresh() }
    }

    fun query(): IngredientQuery? {
      val label = name.text.toString().trim()
      val quantity = parseRecipeNumber(amount.text.toString())?.takeIf { it > 0.0 } ?: return null
      return label.takeIf { it.isNotEmpty() }?.let { IngredientQuery(id, it, quantity, unit) }
    }

    fun resolved(): RecipeIngredient? {
      val query = query() ?: return null
      val profile = nutrition ?: return null
      if (profile.factor(query.amount, query.unit) == null) return null
      return RecipeIngredient(query.name, query.amount, query.unit, profile)
    }

    private fun updateUnitLabel() {
      val label = activity.getString(
          if (unit == IngredientUnit.GRAMS) R.string.recipe_grams else R.string.recipe_portion,
      )
      unitButton.text = label
      unitButton.contentDescription = activity.getString(R.string.recipe_change_unit, label)
    }

    fun needsConversion(): Boolean = nutrition?.let { it.factor(1.0, unit) == null } == true
  }

  private fun showUnresolvedStatus() {
    showStatus(if (rows.any { it.needsConversion() }) {
      R.string.recipe_conversion_required
    } else {
      R.string.recipe_needs_values
    })
  }

  private fun calculate() {
    if (calculating || !validateRows()) return
    val pending = rows.filter { it.nutrition == null }
    if (pending.isEmpty()) {
      finishCalculation()
      return
    }
    val key = validatedApiKey() ?: return
    val queries = pending.mapNotNull { it.query() }
    val revisions = pending.associate { it.id to it.revision }
    runCalculation(R.string.recipe_calculating, {
      NutritionApiClient().estimateIngredients(key, queries)
    }) { result ->
      result.onSuccess { estimates ->
        rows.forEach { row ->
          if (revisions[row.id] == row.revision) estimates[row.id]?.let {
            row.nutrition = it
            row.publishNutrition = true
          }
        }
      }
      if (result.isSuccess) {
        finishCalculation()
      } else {
        refresh()
        showStatus(R.string.recipe_calculation_failed)
      }
    }
  }

  private fun finishCalculation() {
    val ingredients = resolvedRows()
    refresh()
    when {
      ingredients.size != rows.size -> showUnresolvedStatus()
      portionUnit == RecipePortionUnit.COOKED_GRAMS && currentYield(ingredients) == null ->
        estimateCookedWeight(ingredients)
      !isReadyToSave(ingredients) -> showStatus(R.string.recipe_portion_amounts_needed)
      portionUnit == null -> view.smoothScrollTo(0, 0)
      else -> portionSummary.requestRectangleOnScreen(
          Rect(0, 0, portionSummary.width, portionSummary.height),
      )
    }
  }

  private fun estimateCookedWeight(ingredients: List<RecipeIngredient>) {
    val key = validatedApiKey() ?: return
    val isCooked = cooked.isChecked
    val note = currentCookingNote()
    runCalculation(R.string.recipe_estimating_cooked_weight, {
      NutritionApiClient().estimateRecipeWeight(key, ingredients, isCooked, note)
    }) { result ->
      if (ingredients == resolvedRows() && ingredients.size == rows.size &&
          isCooked == cooked.isChecked && note == currentCookingNote()) {
        val grams = result.getOrNull()
        if (grams != null) {
          estimatedYield = CookedYield(grams, note, isCooked)
          estimatedIngredients = ingredients
          finishCalculation()
        } else {
          refresh()
          if (portionUnit == RecipePortionUnit.COOKED_GRAMS) {
            showStatus(R.string.recipe_cooked_weight_failed)
          }
        }
      } else {
        refresh()
      }
    }
  }

  private fun validatedApiKey(): String? {
    val config = AppConfigRepository(activity)
    val key = config.getApiKey()
    if (!key.isNullOrBlank() && config.hasValidatedApiKey()) return key
    showStatus(R.string.recipe_key_required)
    return null
  }

  private fun <T> runCalculation(message: Int, work: () -> T, completed: (Result<T>) -> Unit) {
    calculating = true
    onActionChanged(Action.CALCULATING)
    showStatus(message)
    Thread {
      val result = runCatching(work)
      activity.runOnUiThread {
        if (activity.isDestroyed || activity.isFinishing) return@runOnUiThread
        calculating = false
        completed(result)
      }
    }.start()
  }

  private fun currentYield(ingredients: List<RecipeIngredient>): CookedYield? =
      estimatedYield?.takeIf {
        ingredients.size == rows.size && ingredients == estimatedIngredients &&
            cooked.isChecked == it.isCooked && currentCookingNote() == it.note
      }

  private fun currentCookingNote(): String =
      if (cooked.isChecked) cookingNote.text.toString().trim() else ""

  private fun readBatch(estimate: CookedYield?): RecipeBatch? {
    val unit = portionUnit ?: return null
    val batch = when (unit) {
      RecipePortionUnit.COOKED_GRAMS -> estimate?.grams
      RecipePortionUnit.SERVINGS -> parseRecipeNumber(servingsInBatch.text.toString())
    }?.takeIf { it > 0.0 } ?: return null
    return RecipeBatch(unit, batch)
  }

  private fun readEaten(): Double? =
      if (portionUnit == RecipePortionUnit.COOKED_GRAMS) {
        parseRecipeNumber(gramsEaten.text.toString())?.takeIf { it > 0.0 }
      } else {
        null
      }

  private fun portionSelector(): Spinner = Spinner(activity).apply {
    val options = buildList<Pair<RecipePortionUnit?, Int>> {
      add(null to R.string.recipe_whole)
      add(RecipePortionUnit.COOKED_GRAMS to R.string.recipe_by_cooked_weight)
      if (editsServingBatch) add(RecipePortionUnit.SERVINGS to R.string.recipe_by_servings)
    }
    val labels = options.map { (_, label) -> activity.getString(label) }
    adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_item, labels).apply {
      setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
    }
    contentDescription = activity.getString(R.string.recipe_portion_eaten)
    setSelection(options.indexOfFirst { (unit, _) -> unit == portionUnit })
    onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
      override fun onItemSelected(parent: AdapterView<*>, selected: View?, position: Int, id: Long) {
        portionUnit = options[position].first
        refresh()
      }

      override fun onNothingSelected(parent: AdapterView<*>) = Unit
    }
  }

  private fun validateRows(): Boolean {
    val invalid = rows.firstOrNull { it.query() == null } ?: return true
    if (invalid.name.text.toString().isBlank()) {
      invalid.name.error = activity.getString(R.string.recipe_ingredient_required)
      invalid.name.requestFocus()
    } else {
      invalid.amount.error = activity.getString(R.string.recipe_positive_amount)
      invalid.amount.requestFocus()
    }
    return false
  }

  private fun editNutrition(row: Row) {
    val label = row.name.text.toString().trim()
    if (label.isEmpty()) {
      row.name.error = activity.getString(R.string.recipe_ingredient_required)
      row.name.requestFocus()
      return
    }
    val profile = row.nutrition
    val fields = column().apply { setPadding(dp(16), 0, dp(16), dp(8)) }
    if (profile != null) {
      val query = row.query()
      val factor = query?.let { profile.factor(it.amount, it.unit) }
      fields.addView(TextView(activity).apply {
        setPadding(0, dp(8), 0, dp(8))
        text = when {
          row.needsConversion() -> activity.getString(
              R.string.recipe_missing_conversion, profileLabel(profile),
          )
          factor != null -> activity.getString(
              R.string.recipe_row_details, profileLabel(profile), displayNumber(profile.calories * factor),
              displayNumber(profile.protein * factor), displayNumber(profile.carbs * factor),
              displayNumber(profile.fat * factor),
          )
          else -> profileLabel(profile)
        }
      })
    }
    val basis = profile?.basis ?: row.unit
    var selectedBasis = basis
    val grams = textField(R.string.recipe_grams_per_portion, 18, numeric = true)
    val portion = textField(R.string.recipe_portion_description, 120)
    val brand = textField(R.string.recipe_brand, 120)
    val preparation = textField(R.string.recipe_preparation, 120)
    val nutrientFields = listOf(
        R.string.saved_meals_calories, R.string.saved_meals_protein,
        R.string.saved_meals_carbs, R.string.saved_meals_fat,
    ).map { labelId -> textField(labelId, 18, numeric = true) }
    val basisLabel = TextView(activity)
    fun updateBasis() {
      basisLabel.setText(if (selectedBasis == IngredientUnit.GRAMS) {
        R.string.recipe_per_100_g
      } else {
        R.string.recipe_per_portion
      })
    }
    fields.addView(unitSelector(basis) { selectedBasis = it; updateBasis() })
    fields.addView(basisLabel)
    updateBasis()
    listOf(brand, preparation, portion, grams).forEach { fields.addView(it) }
    nutrientFields.forEach { fields.addView(it) }
    if (profile != null) {
      brand.setText(profile.brand)
      preparation.setText(profile.preparation)
      portion.setText(profile.portionDescription)
      grams.setText(profile.gramsPerPortion?.let(::decimal).orEmpty())
      listOf(profile.calories, profile.protein, profile.carbs, profile.fat).forEachIndexed { index, value ->
        nutrientFields[index].setText(decimal(value))
      }
    }
    val dialog = AlertDialog.Builder(activity)
        .setTitle(R.string.recipe_edit_values)
        .setView(ScrollView(activity).apply { addView(fields) })
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(R.string.saved_meals_save_changes, null)
        .create()
    dialog.setOnShowListener {
      dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val portionDescription = portion.text.toString().trim()
        if (selectedBasis == IngredientUnit.PORTION && portionDescription.isEmpty()) {
          portion.error = activity.getString(R.string.recipe_portion_required)
          portion.requestFocus()
          return@setOnClickListener
        }
        val gramsText = grams.text.toString().trim()
        val gramsValue = parseRecipeNumber(gramsText)?.takeIf { it > 0.0 }
        if (gramsText.isNotEmpty() && gramsValue == null) {
          grams.error = activity.getString(R.string.recipe_positive_amount)
          grams.requestFocus()
          return@setOnClickListener
        }
        val values = nutrientFields.map { field ->
          parseRecipeNumber(field.text.toString()) ?: run {
            field.error = activity.getString(R.string.recipe_nonnegative_number)
            field.requestFocus()
            return@setOnClickListener
          }
        }
        row.revision++
        val brandName = brand.text.toString().trim()
        val preparationName = preparation.text.toString().trim()
        val sameServing = profile != null && profile.brand == brandName &&
            profile.preparation == preparationName && profile.basis == selectedBasis &&
            profile.portionDescription == portionDescription
        row.nutrition = IngredientNutrition(
            id = if (sameServing) requireNotNull(profile).id else UUID.randomUUID().toString(),
            name = profile?.name ?: label, brand = brandName,
            preparation = preparationName, basis = selectedBasis,
            portionDescription = portionDescription, gramsPerPortion = gramsValue,
            calories = values[0], protein = values[1], carbs = values[2], fat = values[3],
        )
        row.publishNutrition = true
        dialog.dismiss()
        refresh()
      }
    }
    dialog.show()
  }

  private fun refresh() {
    if (!calculating) status.visibility = View.GONE
    val resolved = resolvedRows()
    onActionChanged(action(resolved))
    refreshPortion(resolved)
    summary.visibility = if (resolved.isEmpty()) View.GONE else View.VISIBLE
    summary.setTypeface(summary.typeface, if (portionUnit == null) Typeface.BOLD else Typeface.NORMAL)
    if (resolved.isNotEmpty()) {
      val values = RecipeIngredient.totals(resolved)
      val label = if (resolved.size == rows.size) R.string.recipe_total else R.string.recipe_partial
      summary.text = activity.getString(
          label, displayNumber(floor(values[0] + 0.5)), displayNumber(floor(values[1] + 0.5)),
          displayNumber(floor(values[2] + 0.5)), displayNumber(floor(values[3] + 0.5)),
      )
    }
  }

  private fun refreshPortion(ingredients: List<RecipeIngredient>) {
    val byWeight = portionUnit == RecipePortionUnit.COOKED_GRAMS
    val servings = portionUnit == RecipePortionUnit.SERVINGS
    gramsEaten.visibility = if (byWeight && savedMeal == null) View.VISIBLE else View.GONE
    cookingNote.visibility = if (cooked.isChecked) View.VISIBLE else View.GONE
    cookedWeight.visibility = if (byWeight) View.VISIBLE else View.GONE
    servingsInBatch.visibility = if (servings) View.VISIBLE else View.GONE

    val estimate = currentYield(ingredients)
    cookedWeight.text = if (estimate != null) {
      activity.getString(
          if (estimate.isCooked) R.string.recipe_estimated_cooked_weight else R.string.recipe_estimated_weight,
          displayNumber(estimate.grams),
      )
    } else {
      activity.getString(R.string.recipe_cooked_weight_needed)
    }
    val batch = readBatch(estimate)
    val eaten = if (savedMeal == null) readEaten() else null
    val ratio = eaten?.let { batch?.fraction(it) }
    portionSummary.visibility =
        if (batch != null && eaten != null && ingredients.size == rows.size) View.VISIBLE else View.GONE
    if (ratio != null && ingredients.size == rows.size) {
      val values = RecipeIngredient.totals(ingredients).map { displayNumber(floor(it * ratio + 0.5)) }
      portionSummary.text = activity.getString(
          R.string.recipe_your_portion, values[0], values[1], values[2], values[3],
      )
    } else {
      portionSummary.setText(R.string.recipe_portion_exceeds_batch)
    }
  }

  private fun resolvedRows(): List<RecipeIngredient> = rows.mapNotNull { it.resolved() }

  private fun profileLabel(profile: IngredientNutrition): String {
    val basis = if (profile.basis == IngredientUnit.GRAMS) {
      activity.getString(R.string.recipe_per_100_g)
    } else {
      activity.getString(R.string.recipe_based_on_portion, profile.portionDescription)
    }
    return listOf(profile.name, profile.brand, profile.preparation, basis)
        .filter { it.isNotBlank() }.distinct().joinToString(" · ")
  }

  private fun showStatus(message: Int) {
    status.setText(message)
    status.visibility = View.VISIBLE
    status.post {
      if (status.isShown) status.requestRectangleOnScreen(Rect(0, 0, status.width, status.height))
    }
  }

  private fun unitSelector(
      selected: IngredientUnit,
      changed: (IngredientUnit) -> Unit,
  ): RadioGroup = RadioGroup(activity).apply {
    orientation = LinearLayout.HORIZONTAL
    val grams = RadioButton(activity).apply { id = View.generateViewId(); setText(R.string.recipe_grams) }
    val portion = RadioButton(activity).apply { id = View.generateViewId(); setText(R.string.recipe_portion) }
    addView(grams)
    addView(portion)
    check(if (selected == IngredientUnit.GRAMS) grams.id else portion.id)
    setOnCheckedChangeListener { _, id ->
      changed(if (id == grams.id) IngredientUnit.GRAMS else IngredientUnit.PORTION)
    }
  }

  private fun column() = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

  private fun button(label: Int, action: () -> Unit) = Button(activity).apply {
    setText(label)
    setBackgroundResource(R.drawable.widget_button_background)
    setOnClickListener { action() }
  }

  private fun iconButton(icon: Int, label: Int, action: () -> Unit) = ImageButton(activity).apply {
    val background = TypedValue()
    activity.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, background, true)
    setBackgroundResource(background.resourceId)
    setImageResource(icon)
    scaleType = ImageView.ScaleType.CENTER
    contentDescription = activity.getString(label)
    setOnClickListener { action() }
  }

  private fun textField(label: Int, maxLength: Int, numeric: Boolean = false) =
      EditText(activity).apply {
        setHint(label)
        isSingleLine = true
        inputType = if (numeric) {
          InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        } else {
          InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        filters = arrayOf(InputFilter.LengthFilter(maxLength))
      }

  private fun decimal(value: Double): String =
      java.math.BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()

  private fun displayNumber(value: Double): String =
      NumberFormat.getNumberInstance().apply { maximumFractionDigits = 1 }.format(value)

  private fun dp(value: Int): Int = (value * activity.resources.displayMetrics.density).roundToInt()
}
