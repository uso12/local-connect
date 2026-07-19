package com.localconnect.speedtest.ai

import android.content.Context
import android.text.InputFilter
import android.view.LayoutInflater
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.TextView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.textfield.TextInputLayout
import com.localconnect.speedtest.R
import com.localconnect.speedtest.model.ProfileOptions

data class ProfileDraftSelection(
    val bio: String?,
    val interests: String?,
    val work: String?,
    val school: String?,
    val hometown: String?,
    val prompts: List<ProfilePromptDraft>,
)

object AiProfileStudioUi {
    fun showInput(
        context: Context,
        onGenerate: (notes: String, tone: ProfileTone) -> Unit,
    ) {
        val view = LayoutInflater.from(context).inflate(
            R.layout.sheet_ai_profile_input,
            FrameLayout(context),
            false,
        )
        val dialog = BottomSheetDialog(context, R.style.Theme_LocalConnect_BottomSheet)
        dialog.setContentView(view)
        val notes = view.findViewById<EditText>(R.id.editAiNotes)
        val notesLayout = view.findViewById<TextInputLayout>(R.id.layoutAiNotes)
        val tones = view.findViewById<RadioGroup>(R.id.groupAiTone)
        view.findViewById<MaterialButton>(R.id.buttonAiCancel).setOnClickListener { dialog.dismiss() }
        view.findViewById<MaterialButton>(R.id.buttonAiGenerate).setOnClickListener {
            val value = notes.text.toString().trim()
            if (value.isBlank()) {
                notesLayout.error = context.getString(R.string.ai_profile_notes_required)
                return@setOnClickListener
            }
            notesLayout.error = null
            val tone = when (tones.checkedRadioButtonId) {
                R.id.radioAiWitty -> ProfileTone.WITTY
                R.id.radioAiDirect -> ProfileTone.DIRECT
                else -> ProfileTone.WARM
            }
            dialog.dismiss()
            onGenerate(value, tone)
        }
        dialog.show()
    }

    fun showResult(
        context: Context,
        result: AiResult.ProfileDraftResult,
        onApply: (ProfileDraftSelection) -> Unit,
    ) {
        val view = LayoutInflater.from(context).inflate(
            R.layout.sheet_ai_profile_result,
            FrameLayout(context),
            false,
        )
        val dialog = BottomSheetDialog(context, R.style.Theme_LocalConnect_BottomSheet)
        dialog.setContentView(view)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        view.findViewById<TextView>(R.id.textAiResultSource).text =
            context.getString(R.string.ai_profile_result_source, result.model)
        val list = view.findViewById<LinearLayout>(R.id.aiSuggestionList)
        val fields = mutableListOf<FieldSuggestion>()
        addField(context, list, fields, R.string.ai_field_bio, result.draft.bio, ProfileDraftJsonValidator.MAX_BIO_CHARS)
        addField(
            context,
            list,
            fields,
            R.string.ai_field_interests,
            result.draft.interests,
            ProfileDraftJsonValidator.MAX_INTERESTS_CHARS,
        )
        addField(context, list, fields, R.string.ai_field_work, result.draft.work, ProfileDraftJsonValidator.MAX_WORK_CHARS)
        addField(context, list, fields, R.string.ai_field_school, result.draft.school, ProfileDraftJsonValidator.MAX_SCHOOL_CHARS)
        addField(
            context,
            list,
            fields,
            R.string.ai_field_hometown,
            result.draft.hometown,
            ProfileDraftJsonValidator.MAX_HOMETOWN_CHARS,
        )
        val promptFields = result.draft.prompts
            .filter { it.answer.isNotBlank() }
            .map { prompt ->
                val label = context.getString(
                    R.string.ai_field_prompt,
                    ProfileOptions.promptLabel(context, prompt.key),
                )
                addSuggestion(context, list, label, prompt.answer, ProfileDraftJsonValidator.MAX_PROMPT_ANSWER_CHARS)
                    .let { PromptSuggestion(prompt.key, it) }
            }

        view.findViewById<MaterialButton>(R.id.buttonAiResultCancel).setOnClickListener { dialog.dismiss() }
        view.findViewById<MaterialButton>(R.id.buttonAiApply).setOnClickListener {
            fun selected(index: Int): String? = fields.getOrNull(index)?.selectedValue()
            onApply(
                ProfileDraftSelection(
                    bio = selected(0),
                    interests = selected(1),
                    work = selected(2),
                    school = selected(3),
                    hometown = selected(4),
                    prompts = promptFields.mapNotNull { suggestion ->
                        suggestion.field.selectedValue()?.let { ProfilePromptDraft(suggestion.key, it) }
                    },
                ),
            )
            dialog.dismiss()
        }
        dialog.show()
    }

    private fun addField(
        context: Context,
        parent: LinearLayout,
        fields: MutableList<FieldSuggestion>,
        labelRes: Int,
        value: String,
        maxChars: Int,
    ) {
        fields += if (value.isBlank()) {
            FieldSuggestion(null, null)
        } else {
            addSuggestion(context, parent, context.getString(labelRes), value, maxChars)
        }
    }

    private fun addSuggestion(
        context: Context,
        parent: LinearLayout,
        label: String,
        value: String,
        maxChars: Int,
    ): FieldSuggestion {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_profile_field)
            val padding = dp(context, 12)
            setPadding(padding, padding, padding, padding)
        }
        val check = MaterialCheckBox(context).apply {
            text = label
            isChecked = true
        }
        val input = com.google.android.material.textfield.TextInputEditText(context).apply {
            setText(value)
            maxLines = 4
            filters = arrayOf(InputFilter.LengthFilter(maxChars))
        }
        val inputLayout = TextInputLayout(context).apply {
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            addView(input, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ))
        }
        card.addView(check)
        card.addView(inputLayout)
        parent.addView(card, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = dp(context, 10) })
        return FieldSuggestion(check, input)
    }

    private fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    private data class FieldSuggestion(
        val check: CheckBox?,
        val input: EditText?,
    ) {
        fun selectedValue(): String? = if (check?.isChecked == true) input?.text?.toString()?.trim() else null
    }

    private data class PromptSuggestion(val key: String, val field: FieldSuggestion)
}
