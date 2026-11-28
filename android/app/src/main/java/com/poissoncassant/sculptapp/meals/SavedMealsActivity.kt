package com.poissoncassant.sculptapp.meals

import android.app.AlertDialog
import android.content.ClipData
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.shapes.RectShape
import android.net.Uri
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import com.poissoncassant.sculptapp.R
import com.poissoncassant.sculptapp.ai.NutritionApiClient
import com.poissoncassant.sculptapp.config.AppConfigRepository
import com.poissoncassant.sculptapp.widget.CalorieGradient
import com.poissoncassant.sculptapp.widget.CalorieWidgetRenderer
import com.poissoncassant.sculptapp.widget.WidgetStateRepository
import java.io.File
import java.text.NumberFormat
import java.util.UUID
import kotlin.math.roundToInt

class SavedMealsActivity : ComponentActivity() {
  private lateinit var repository: WidgetStateRepository
  private lateinit var saveButton: Button
  private lateinit var calculationSpinner: ProgressBar
  private val customFields = mutableListOf<EditText>()
  private var recipeEditor: RecipeMealEditor? = null
  private var ingredientMode = true
  private var selectedMealId: String? = null
  private var historyPortionText: String? = null
  private var historyUnit: RecipePortionUnit? = null
  private var searchField: EditText? = null
  private var submitted = false
  private val importRecipeLauncher =
      registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importRecipe(uri)
      }
  private val editMealLauncher =
      registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
          historyPortionText = null
          historyUnit = null
          recreate()
        }
      }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    WindowCompat.setDecorFitsSystemWindows(window, false)
    repository = WidgetStateRepository(this)
    val showHistory = intent.action == ACTION_HISTORY
    val editMealId = intent.getStringExtra(EXTRA_EDIT_MEAL_ID)
    val mealToEdit = editMealId?.let { id -> repository.readSavedMeals().firstOrNull { it.id == id } }
    if (editMealId != null && mealToEdit == null) {
      finishEditing(success = false)
      return
    }

    val widgetState = repository.readState()
    val root = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      isFocusableInTouchMode = true
      background = ShapeDrawable(RectShape()).apply {
        shaderFactory = object : ShapeDrawable.ShaderFactory() {
          override fun resize(width: Int, height: Int) =
              CalorieGradient.createShader(widgetState, width, height)
        }
      }
    }
    val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    saveButton = Button(this).apply {
      setText(when {
        showHistory -> R.string.saved_meals_log_one
        mealToEdit != null -> R.string.saved_meals_save_changes
        else -> R.string.saved_meals_save
      })
      setBackgroundResource(R.drawable.widget_button_background)
      minimumHeight = dp(48)
    }
    calculationSpinner = ProgressBar(this, null, android.R.attr.progressBarStyleSmall).apply {
      visibility = View.GONE
      importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    val shareButton = if (showHistory) {
      headerAction(R.drawable.ic_recipe_share, R.string.saved_meals_share) {
        val id = selectedMealId
        repository.readSavedMeals().firstOrNull { it.id == id }?.let(::shareRecipe)
      }.apply { visibility = View.GONE }
    } else {
      null
    }
    root.addView(LinearLayout(this).apply {
      gravity = Gravity.CENTER_VERTICAL
      setPadding(0, 0, 0, dp(8))
      addView(TextView(this@SavedMealsActivity).apply {
        setText(when {
          showHistory -> R.string.widget_history
          mealToEdit != null -> R.string.saved_meals_edit
          else -> R.string.widget_custom_meal
        })
        setTextColor(Color.WHITE)
        textSize = 24f
        setTypeface(typeface, Typeface.BOLD)
      }, LinearLayout.LayoutParams(0, -2, 1f))
      if (shareButton != null) {
        addView(shareButton, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(8) })
        addView(headerAction(R.drawable.ic_recipe_import, R.string.saved_meals_import) {
          importRecipeLauncher.launch(arrayOf("*/*"))
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
      }
    })
    root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
    root.addView(LinearLayout(this).apply {
      gravity = android.view.Gravity.CENTER_VERTICAL
      setPadding(0, dp(8), 0, 0)
      addView(ImageButton(this@SavedMealsActivity).apply {
        setImageResource(R.drawable.ic_capture_back)
        setBackgroundResource(R.drawable.capture_control_background)
        contentDescription = getString(R.string.meal_capture_back)
        setOnClickListener { finish() }
      }, LinearLayout.LayoutParams(dp(48), dp(48)))
      addView(FrameLayout(this@SavedMealsActivity).apply {
        addView(saveButton, FrameLayout.LayoutParams(-1, -2))
        addView(calculationSpinner, FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
      }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(12) })
    })

    if (shareButton != null) {
      buildHistory(body, savedInstanceState, shareButton)
    } else {
      buildMealEditor(body, savedInstanceState, mealToEdit)
    }

    ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
      val safeArea = insets.getInsets(
          WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or
              WindowInsetsCompat.Type.ime(),
      )
      view.setPadding(safeArea.left + dp(16), safeArea.top + dp(12),
          safeArea.right + dp(16), safeArea.bottom + dp(12))
      insets
    }
    setContentView(root)
    root.requestFocus()
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    outState.putStringArrayList(STATE_FIELDS, ArrayList(customFields.map { it.text.toString() }))
    outState.putString(STATE_SELECTED_MEAL, selectedMealId)
    outState.putString(STATE_HISTORY_PORTION, historyPortionText)
    outState.putString(STATE_HISTORY_UNIT, historyUnit?.name)
    outState.putString(STATE_SEARCH, searchField?.text?.toString())
    outState.putBoolean(STATE_INGREDIENT_MODE, ingredientMode)
    outState.putBundle(STATE_RECIPE_DRAFT, recipeEditor?.draft())
  }

  private fun headerAction(icon: Int, label: Int, action: () -> Unit) = ImageButton(this).apply {
    setImageResource(icon)
    setBackgroundResource(R.drawable.capture_control_background)
    contentDescription = getString(label)
    setOnClickListener { action() }
  }

  private fun shareRecipe(meal: SavedMeal) {
    runCatching {
      val directory = File(cacheDir, "shared-recipes")
      directory.mkdirs()
      val file = File.createTempFile("sculpt-", ".sculptrecipe", directory)
      file.writeText(SculptRecipeFile.encode(meal))
      val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
      val send = Intent(Intent.ACTION_SEND).apply {
        type = "application/octet-stream"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, meal.name)
        clipData = ClipData.newRawUri(meal.name, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
      }
      startActivity(Intent.createChooser(send, getString(R.string.saved_meals_share)))
    }.onFailure {
      Toast.makeText(this, R.string.saved_meals_share_failed, Toast.LENGTH_LONG).show()
    }
  }

  private fun importRecipe(uri: Uri) {
    Thread {
      val result = runCatching {
        val meal = contentResolver.openInputStream(uri)?.use(SculptRecipeFile::decode)
            ?: error("Could not open recipe")
        repository.importSavedMeal(meal)
      }
      runOnUiThread {
        if (isDestroyed || isFinishing) return@runOnUiThread
        val message = if (result.isSuccess) {
          searchField?.text?.clear()
          recreate()
          R.string.saved_meals_imported
        } else {
          R.string.saved_meals_import_failed
        }
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
      }
    }.start()
  }

  private fun buildMealEditor(body: LinearLayout, state: Bundle?, mealToEdit: SavedMeal?) {
    ingredientMode = state?.getBoolean(STATE_INGREDIENT_MODE)
        ?: (mealToEdit == null || mealToEdit.ingredients.isNotEmpty())
    fun showAction(action: RecipeMealEditor.Action) {
      val calculating = ingredientMode && action == RecipeMealEditor.Action.CALCULATING
      calculationSpinner.visibility = if (calculating) View.VISIBLE else View.GONE
      saveButton.isEnabled = !calculating
      saveButton.contentDescription =
          if (calculating) getString(R.string.recipe_calculating_meal) else null
      saveButton.setText(when {
        calculating -> ""
        ingredientMode && action == RecipeMealEditor.Action.CALCULATE -> getString(R.string.recipe_calculate)
        mealToEdit != null -> getString(R.string.saved_meals_save_changes)
        ingredientMode -> getString(R.string.saved_meals_save)
        else -> getString(R.string.saved_meals_log_one)
      })
    }
    val recipe = RecipeMealEditor(
        this, mealToEdit, repository.readValidatedIngredients(), state?.getBundle(STATE_RECIPE_DRAFT),
        onActionChanged = ::showAction,
    ) { meal, profiles, eaten -> saveCustomMeal(meal, mealToEdit != null, profiles, eaten) }
    recipeEditor = recipe

    val manual = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    buildManualFields(manual, state, mealToEdit)
    val modes = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
    val ingredientsTab = RadioButton(this).apply {
      id = View.generateViewId()
      setText(R.string.recipe_ingredients_tab)
    }
    val manualTab = RadioButton(this).apply {
      id = View.generateViewId()
      setText(R.string.recipe_manual_tab)
    }
    modes.addView(ingredientsTab, RadioGroup.LayoutParams(0, -2, 1f))
    modes.addView(manualTab, RadioGroup.LayoutParams(0, -2, 1f))
    body.addView(modes)
    body.addView(recipe.view, LinearLayout.LayoutParams(-1, 0, 1f))
    body.addView(manual, LinearLayout.LayoutParams(-1, 0, 1f))

    fun updateMode() {
      recipe.view.visibility = if (ingredientMode) View.VISIBLE else View.GONE
      manual.visibility = if (ingredientMode) View.GONE else View.VISIBLE
      showAction(recipe.action())
    }
    modes.check(if (ingredientMode) ingredientsTab.id else manualTab.id)
    modes.setOnCheckedChangeListener { _, checked ->
      ingredientMode = checked == ingredientsTab.id
      updateMode()
    }
    updateMode()
    saveButton.setOnClickListener {
      if (submitted) return@setOnClickListener
      if (ingredientMode) recipe.performAction() else saveManualMeal(mealToEdit)
    }
  }

  private fun buildManualFields(body: LinearLayout, state: Bundle?, mealToEdit: SavedMeal?) {
    val fields = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    body.addView(ScrollView(this).apply { addView(fields) }, LinearLayout.LayoutParams(-1, -1))
    val labels = listOf(
        if (mealToEdit == null) R.string.saved_meals_optional_name else R.string.saved_meals_name,
        R.string.saved_meals_calories, R.string.saved_meals_protein,
        R.string.saved_meals_carbs, R.string.saved_meals_fat,
    )
    val restored = state?.getStringArrayList(STATE_FIELDS) ?: mealToEdit?.let { meal ->
      listOf(
          meal.name, meal.calories.toString(), meal.proteinGrams.toString(),
          meal.carbsGrams.toString(), meal.fatGrams.toString(),
      )
    }
    labels.forEachIndexed { index, label ->
      fields.addView(TextView(this).apply {
        setText(label)
        setTextColor(Color.WHITE)
        setPadding(0, dp(8), 0, 0)
      })
      val field = EditText(this).apply {
        contentDescription = getString(label)
        isSingleLine = true
        inputType = if (index == 0) {
          InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        } else {
          InputType.TYPE_CLASS_NUMBER
        }
        filters = arrayOf(InputFilter.LengthFilter(if (index == 0) 120 else 10))
        setText(restored?.getOrNull(index).orEmpty())
      }
      customFields.add(field)
      fields.addView(field, LinearLayout.LayoutParams(-1, -2))
    }
  }

  private fun saveManualMeal(mealToEdit: SavedMeal?) {
    val name = customFields.first().text.toString().trim()
    if (name.isEmpty() && mealToEdit != null) {
      customFields.first().error = getString(R.string.saved_meals_required)
      return
    }
    val values = customFields.drop(1).map { field ->
      val value = field.text.toString().toIntOrNull()
      if (value == null || value < 0) {
        field.error = getString(R.string.saved_meals_invalid_number)
        return
      }
      value
    }
    val (calories, protein, carbs, fat) = values
    saveCustomMeal(
        SavedMeal(mealToEdit?.id ?: UUID.randomUUID().toString(), name, calories, protein, carbs, fat),
        mealToEdit != null,
    )
  }

  private fun saveCustomMeal(
      meal: SavedMeal,
      editing: Boolean,
      profiles: List<IngredientNutrition> = emptyList(),
      eaten: Double? = null,
  ) {
    if (editing) {
      finishEditing(repository.updateSavedMeal(meal, profiles))
    } else {
      complete(repository.saveAndLogCustomMeal(meal, profiles, eaten))
    }
  }

  private fun buildHistory(body: LinearLayout, state: Bundle?, shareButton: ImageButton) {
    val meals = repository.readSavedMeals().asReversed()
    val mealsById = meals.associateBy { it.id }.toMutableMap()
    val estimating = mutableSetOf<String>()
    val failedEstimates = mutableSetOf<String>()
    selectedMealId = state?.getString(STATE_SELECTED_MEAL)?.takeIf { it in mealsById }
    historyPortionText = state?.getString(STATE_HISTORY_PORTION)
    historyUnit = state?.getString(STATE_HISTORY_UNIT)?.let { RecipePortionUnit.valueOf(it) }
    val search = EditText(this).apply {
      setHint(R.string.saved_meals_search)
      isSingleLine = true
      setText(state?.getString(STATE_SEARCH).orEmpty())
    }
    searchField = search
    body.addView(search, LinearLayout.LayoutParams(-1, -2))
    val empty = TextView(this).apply {
      setTextColor(Color.WHITE)
      setPadding(0, dp(12), 0, 0)
      setText(if (meals.isEmpty()) R.string.saved_meals_empty else R.string.saved_meals_no_results)
    }
    body.addView(empty)
    val list = ListView(this).apply { itemsCanFocus = true }
    body.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
    val portionInput = EditText(this).apply {
      inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
      isSingleLine = true
      filters = arrayOf(InputFilter.LengthFilter(18))
    }
    val unitButton = Button(this).apply {
      setAllCaps(false)
      setBackgroundResource(R.drawable.widget_button_background)
    }
    val portionRow = LinearLayout(this).apply {
      gravity = android.view.Gravity.CENTER_VERTICAL
      addView(portionInput, LinearLayout.LayoutParams(0, -2, 1f))
      addView(unitButton, LinearLayout.LayoutParams(-2, dp(48)))
    }
    val batchLabel = TextView(this).apply {
      accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    body.addView(portionRow, LinearLayout.LayoutParams(-1, -2))
    body.addView(batchLabel, LinearLayout.LayoutParams(-1, -2))
    val selectionSummary = layoutInflater.inflate(R.layout.saved_meals_selection_summary, body, false)
    val remainingValue = selectionSummary.findViewById<TextView>(R.id.saved_meals_remaining_value)
    val addedValue = selectionSummary.findViewById<TextView>(R.id.saved_meals_added_value)
    val addedMacros = selectionSummary.findViewById<TextView>(R.id.saved_meals_added_macros)
    body.addView(selectionSummary)

    fun updatePreview() {
      val meal = selectedMealId?.let { mealsById[it] }
      val unit = historyUnit
      val text = portionInput.text.toString()
      val amount = parseRecipeNumber(text)
      val serving = if (amount == null || unit == null) null else meal?.forLogging(amount, unit)
      portionInput.error = when {
        text.isBlank() || serving != null || unit == null || meal?.loggingBatch(unit) == null -> null
        amount == null || amount <= 0.0 -> getString(R.string.recipe_positive_amount)
        else -> getString(R.string.recipe_portion_exceeds_batch)
      }
      saveButton.isEnabled = serving != null
      saveButton.alpha = if (serving != null) 1f else 0.5f
      selectionSummary.visibility = if (serving != null) View.VISIBLE else View.GONE
      if (serving == null) return

      val remainingAfter = repository.readState().caloriesRemaining.toLong() - serving.calories
      remainingValue.text = getString(R.string.widget_remaining_format, remainingAfter)
      addedValue.text = getString(R.string.saved_meals_calories_to_add, serving.calories)
      addedMacros.text = getString(R.string.saved_meals_macros_to_add,
          serving.proteinGrams, serving.carbsGrams, serving.fatGrams)
    }

    fun showPortionInput(resetAmount: Boolean = true) {
      val meal = selectedMealId?.let { mealsById[it] }
      shareButton.visibility = if (meal == null) View.GONE else View.VISIBLE
      portionRow.visibility = if (meal == null) View.GONE else View.VISIBLE
      batchLabel.visibility = if (meal == null) View.GONE else View.VISIBLE
      if (meal != null) {
        val unit = historyUnit ?: meal.preferredPortionUnit()
        historyUnit = unit
        val batch = meal.loggingBatch(unit)
        val cooked = unit == RecipePortionUnit.COOKED_GRAMS
        val label = getString(if (cooked) R.string.recipe_grams else R.string.recipe_portion)
        unitButton.text = label
        unitButton.contentDescription = getString(R.string.recipe_change_unit, label)
        portionInput.setHint(if (cooked) R.string.recipe_grams_eaten else R.string.recipe_servings_eaten)
        portionInput.isEnabled = batch != null || meal.id in estimating
        batchLabel.text = when {
          batch != null -> getString(
              when {
                !cooked -> R.string.recipe_history_batch
                meal.isCooked -> R.string.recipe_estimated_cooked_weight
                else -> R.string.recipe_estimated_weight
              },
              NumberFormat.getNumberInstance().format(batch.amount),
          )
          meal.id in estimating -> getString(R.string.recipe_estimating_cooked_weight)
          meal.ingredients.isEmpty() -> getString(R.string.recipe_history_grams_unavailable)
          meal.id in failedEstimates -> getString(R.string.recipe_history_retry_weight)
          else -> getString(R.string.recipe_history_weight_key)
        }
        val canRetry = batch == null && meal.id in failedEstimates && meal.id !in estimating
        batchLabel.isClickable = canRetry
        batchLabel.isFocusable = canRetry
        if (resetAmount) {
          val initialAmount = if (!cooked && meal.batch == null && meal.cookedYield == null) "1" else ""
          portionInput.setText(historyPortionText ?: initialAmount)
        }
      }
      updatePreview()
    }

    fun estimateWeightIfNeeded() {
      val meal = selectedMealId?.let { mealsById[it] } ?: return
      val unit = RecipePortionUnit.COOKED_GRAMS
      if (historyUnit != unit || meal.loggingBatch(unit) != null ||
          meal.ingredients.isEmpty() || meal.id in estimating) return
      val config = AppConfigRepository(this)
      val key = config.getApiKey()
      if (key.isNullOrBlank() || !config.hasValidatedApiKey()) {
        showPortionInput(resetAmount = false)
        return
      }
      estimating.add(meal.id)
      failedEstimates.remove(meal.id)
      showPortionInput(resetAmount = false)
      Thread {
        val updated = runCatching {
          NutritionApiClient().estimateRecipeWeight(key, meal.ingredients, meal.isCooked, meal.cookingNote)
              ?.let { repository.cacheCookedYield(meal, it) }
        }.getOrNull()
        runOnUiThread {
          if (isDestroyed || isFinishing) return@runOnUiThread
          estimating.remove(meal.id)
          if (meal.id !in mealsById) return@runOnUiThread
          if (updated == null) failedEstimates.add(meal.id) else mealsById[meal.id] = updated
          if (selectedMealId == meal.id) showPortionInput(resetAmount = false)
        }
      }.start()
    }

    unitButton.setOnClickListener {
      historyUnit = if (historyUnit == RecipePortionUnit.COOKED_GRAMS) {
        RecipePortionUnit.SERVINGS
      } else {
        RecipePortionUnit.COOKED_GRAMS
      }
      historyPortionText = ""
      showPortionInput()
      estimateWeightIfNeeded()
    }
    batchLabel.setOnClickListener { estimateWeightIfNeeded() }

    fun filter(query: String) {
      val visibleMeals = mealsById.values.filter { it.name.contains(query.trim(), ignoreCase = true) }
      empty.setText(if (mealsById.isEmpty()) R.string.saved_meals_empty else R.string.saved_meals_no_results)
      list.adapter = object : ArrayAdapter<SavedMeal>(
          this@SavedMealsActivity, R.layout.saved_meal_history_row, visibleMeals,
      ) {
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
          val meal = visibleMeals[position]
          val row = convertView ?: layoutInflater.inflate(R.layout.saved_meal_history_row, parent, false)
          val label = row.findViewById<TextView>(R.id.saved_meal_row_label)
          val selected = row.findViewById<RadioButton>(R.id.saved_meal_row_selected)
          val edit = row.findViewById<ImageButton>(R.id.saved_meal_row_edit)
          val delete = row.findViewById<ImageButton>(R.id.saved_meal_row_delete)

          label.text = getString(R.string.saved_meals_row, meal.name, meal.calories,
              meal.proteinGrams, meal.carbsGrams, meal.fatGrams)
          selected.contentDescription = getString(R.string.saved_meals_select_named, meal.name)
          selected.isChecked = meal.id == selectedMealId
          selected.setOnClickListener {
            if (selectedMealId != meal.id) {
              selectedMealId = meal.id
              historyPortionText = null
              historyUnit = null
              showPortionInput()
              estimateWeightIfNeeded()
              notifyDataSetChanged()
            }
          }
          row.setOnClickListener { selected.performClick() }
          edit.contentDescription = getString(R.string.saved_meals_edit_named, meal.name)
          edit.setOnClickListener {
            editMealLauncher.launch(
                Intent(this@SavedMealsActivity, SavedMealsActivity::class.java)
                    .putExtra(EXTRA_EDIT_MEAL_ID, meal.id),
            )
          }
          delete.contentDescription = getString(R.string.saved_meals_delete_named, meal.name)
          delete.setOnClickListener {
            AlertDialog.Builder(this@SavedMealsActivity)
                .setTitle(R.string.saved_meals_delete)
                .setMessage(getString(R.string.saved_meals_confirm_delete, meal.name))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.saved_meals_delete_action) { _, _ ->
                  repository.deleteSavedMeal(meal.id)
                  mealsById.remove(meal.id)
                  if (selectedMealId == meal.id) {
                    selectedMealId = null
                    historyPortionText = null
                    historyUnit = null
                    showPortionInput()
                  }
                  filter(search.text.toString())
                }
                .show()
          }
          return row
        }
      }
      empty.visibility = if (visibleMeals.isEmpty()) View.VISIBLE else View.GONE
    }

    search.doAfterTextChanged { filter(it.toString()) }
    portionInput.doAfterTextChanged {
      historyPortionText = it?.toString()
      updatePreview()
    }
    filter(search.text.toString())
    showPortionInput()
    estimateWeightIfNeeded()
    saveButton.setOnClickListener {
      if (submitted) return@setOnClickListener
      val id = selectedMealId ?: return@setOnClickListener
      val amount = parseRecipeNumber(portionInput.text.toString()) ?: return@setOnClickListener
      val unit = historyUnit ?: return@setOnClickListener
      complete(repository.logSavedSelection(id, amount, unit))
    }
  }

  private fun finishEditing(success: Boolean) {
    if (!success) {
      Toast.makeText(this, R.string.saved_meals_entry_missing, Toast.LENGTH_LONG).show()
    }
    submitted = true
    setResult(RESULT_OK)
    finish()
  }

  private fun complete(success: Boolean) {
    if (!success) {
      Toast.makeText(this, R.string.saved_meals_log_error, Toast.LENGTH_LONG).show()
      return
    }
    submitted = true
    saveButton.isEnabled = false
    CalorieWidgetRenderer.refreshAll(this, usePartialUpdate = false)
    finish()
  }

  private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

  companion object {
    const val ACTION_HISTORY = "com.poissoncassant.sculptapp.action.MEAL_HISTORY"
    private const val EXTRA_EDIT_MEAL_ID = "editMealId"
    private const val STATE_INGREDIENT_MODE = "ingredientMode"
    private const val STATE_RECIPE_DRAFT = "recipeDraft"
    private const val STATE_FIELDS = "fields"
    private const val STATE_SEARCH = "search"
    private const val STATE_SELECTED_MEAL = "selectedMeal"
    private const val STATE_HISTORY_PORTION = "historyPortion"
    private const val STATE_HISTORY_UNIT = "historyUnit"
  }
}
