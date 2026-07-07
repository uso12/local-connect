package com.localconnect.speedtest

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.View
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.material.button.MaterialButton
import com.localconnect.speedtest.databinding.ActivityProfileBinding
import com.localconnect.speedtest.i18n.LocalizedActivity
import com.localconnect.speedtest.model.ProfileOptions
import com.localconnect.speedtest.model.ProfilePrompt
import com.localconnect.speedtest.model.ProfileStore
import com.localconnect.speedtest.model.UserProfile
import java.io.ByteArrayOutputStream
import java.io.File

class ProfileActivity : LocalizedActivity() {

    private lateinit var binding: ActivityProfileBinding
    private var avatarB64: String = ""
    private val promptRows = mutableListOf<PromptRow>()
    private var promptRecorder: MediaRecorder? = null
    private var recordingRow: PromptRow? = null
    private var recordingFile: File? = null
    private val recordHandler = Handler(Looper.getMainLooper())

    private data class PromptRow(
        val root: View,
        val spinner: Spinner,
        val answer: EditText,
        val recordButton: MaterialButton,
        var audioB64: String = "",
    )

    private val audioPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (!granted) Toast.makeText(this, R.string.profile_record_permission, Toast.LENGTH_SHORT).show()
        }

    private val photoPicker =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri == null) return@registerForActivityResult
            val encoded = encodeAvatar(uri)
            if (encoded == null) {
                Toast.makeText(this, R.string.profile_photo_failed, Toast.LENGTH_SHORT).show()
                return@registerForActivityResult
            }
            avatarB64 = encoded
            renderAvatar()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityProfileBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val profile = ProfileStore.load(this)
        binding.editName.setText(profile.name)
        if (profile.age > 0) binding.editAge.setText(profile.age.toString())
        binding.editEmoji.setText(profile.emoji)
        binding.editBio.setText(profile.bio)
        binding.editInterests.setText(profile.interests)
        binding.editSchool.setText(profile.school)
        binding.editWork.setText(profile.work)
        binding.editHometown.setText(profile.hometown)
        setupSpinner(
            binding.spinnerFaith,
            ProfileOptions.faithKeys,
            ProfileOptions.faithKeys.map { ProfileOptions.faithLabel(this, it) ?: getString(R.string.choice_unspecified) },
            profile.faith,
        )
        setupSpinner(
            binding.spinnerLookingFor,
            ProfileOptions.lookingForKeys,
            ProfileOptions.lookingForKeys.map {
                ProfileOptions.lookingForLabel(this, it) ?: getString(R.string.choice_unspecified)
            },
            profile.lookingFor,
        )
        setupSpinner(
            binding.spinnerFuture,
            ProfileOptions.futureKeys,
            ProfileOptions.futureKeys.map { ProfileOptions.futureLabel(this, it) ?: getString(R.string.choice_unspecified) },
            profile.futurePlan,
        )
        when (profile.gender) {
            "男" -> binding.radioMale.isChecked = true
            "女" -> binding.radioFemale.isChecked = true
            else -> binding.radioSecret.isChecked = true
        }
        avatarB64 = profile.avatarB64
        renderAvatar()
        profile.prompts.forEach { addPromptRow(it) }
        if (promptRows.isEmpty()) addPromptRow(ProfilePrompt())

        binding.buttonPickPhoto.setOnClickListener { photoPicker.launch("image/*") }
        binding.buttonRemovePhoto.setOnClickListener {
            avatarB64 = ""
            renderAvatar()
        }
        binding.buttonAddPrompt.setOnClickListener {
            if (promptRows.size >= UserProfile.MAX_PROMPTS) {
                Toast.makeText(this, R.string.profile_prompt_limit, Toast.LENGTH_SHORT).show()
            } else {
                addPromptRow(ProfilePrompt())
            }
        }
        binding.buttonSave.setOnClickListener { save() }
    }

    override fun onDestroy() {
        stopPromptRecording(save = false)
        super.onDestroy()
    }

    private fun renderAvatar() {
        val bmp = UserProfile(avatarB64 = avatarB64).avatarBitmap()
        if (bmp != null) {
            binding.imageAvatar.setImageBitmap(bmp)
        } else {
            binding.imageAvatar.setImageResource(android.R.drawable.ic_menu_camera)
        }
        binding.buttonRemovePhoto.isEnabled = avatarB64.isNotBlank()
    }

    private fun setupSpinner(spinner: Spinner, keys: List<String>, labels: List<String>, selectedKey: String) {
        spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, labels)
        val idx = keys.indexOf(selectedKey).coerceAtLeast(0)
        spinner.setSelection(idx)
    }

    private fun selectedKey(spinner: Spinner, keys: List<String>): String =
        keys.getOrElse(spinner.selectedItemPosition) { keys.first() }

    private fun addPromptRow(prompt: ProfilePrompt) {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 12, 0, 12)
        }
        val spinner = Spinner(this)
        val promptLabels = ProfileOptions.promptKeys.map { ProfileOptions.promptLabel(this, it) }
        spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, promptLabels)
        spinner.setSelection(ProfileOptions.promptKeys.indexOf(prompt.key).coerceAtLeast(0))
        val answer = EditText(this).apply {
            hint = getString(R.string.profile_prompt_answer_hint)
            setText(prompt.answer)
            maxLines = 3
            minLines = 1
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            filters = arrayOf(android.text.InputFilter.LengthFilter(160))
        }
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val record = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = if (prompt.audioB64.isBlank()) {
                getString(R.string.profile_record_prompt)
            } else {
                getString(R.string.profile_recorded)
            }
        }
        val remove = MaterialButton(this).apply {
            text = getString(R.string.profile_remove_prompt)
        }
        controls.addView(record, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        controls.addView(remove, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = 8
        })
        root.addView(spinner)
        root.addView(answer)
        root.addView(controls)
        val row = PromptRow(root, spinner, answer, record, prompt.audioB64)
        record.setOnClickListener {
            if (recordingRow === row) stopPromptRecording(save = true) else startPromptRecording(row)
        }
        remove.setOnClickListener {
            if (recordingRow === row) stopPromptRecording(save = false)
            promptRows.remove(row)
            binding.listPrompts.removeView(root)
        }
        promptRows.add(row)
        binding.listPrompts.addView(root)
    }

    private fun startPromptRecording(row: PromptRow) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        stopPromptRecording(save = true)
        val file = File(cacheDir, "profile-prompt-${System.currentTimeMillis()}.m4a")
        try {
            @Suppress("DEPRECATION")
            val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(this) else MediaRecorder()
            recorder.setAudioSource(MediaRecorder.AudioSource.MIC)
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            recorder.setAudioEncodingBitRate(24_000)
            recorder.setAudioSamplingRate(16_000)
            recorder.setOutputFile(file.absolutePath)
            recorder.prepare()
            recorder.start()
            promptRecorder = recorder
            recordingRow = row
            recordingFile = file
            row.recordButton.text = getString(R.string.profile_stop_recording)
            recordHandler.postDelayed({ stopPromptRecording(save = true) }, PROMPT_RECORD_LIMIT_MS)
        } catch (e: Exception) {
            promptRecorder = null
            recordingRow = null
            recordingFile = null
            file.delete()
            Toast.makeText(this, getString(R.string.chat_record_failed, e.message ?: e.javaClass.simpleName), Toast.LENGTH_SHORT).show()
        }
    }

    private fun stopPromptRecording(save: Boolean) {
        val recorder = promptRecorder ?: return
        val row = recordingRow
        val file = recordingFile
        recordHandler.removeCallbacksAndMessages(null)
        promptRecorder = null
        recordingRow = null
        recordingFile = null
        runCatching { recorder.stop() }
        runCatching { recorder.release() }
        if (save && row != null && file != null && file.exists()) {
            row.audioB64 = Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
            row.recordButton.text = getString(R.string.profile_recorded)
        } else {
            row?.recordButton?.text = if (row.audioB64.isBlank()) {
                getString(R.string.profile_record_prompt)
            } else {
                getString(R.string.profile_recorded)
            }
        }
        file?.delete()
    }

    /** 相册照片 → 最长边 512px 的 JPEG(80) → base64，控制在几十 KB 内 */
    private fun encodeAvatar(uri: Uri): String? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 512) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val raw = contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, opts)
        } ?: return null
        val scale = 512f / maxOf(raw.width, raw.height)
        val bmp = if (scale < 1f) {
            Bitmap.createScaledBitmap(
                raw, (raw.width * scale).toInt(), (raw.height * scale).toInt(), true,
            )
        } else {
            raw
        }
        val baos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 80, baos)
        Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
    } catch (_: Exception) {
        null
    }

    private fun save() {
        stopPromptRecording(save = true)
        val name = binding.editName.text.toString().trim()
        if (name.isEmpty()) {
            Toast.makeText(this, R.string.profile_name_required, Toast.LENGTH_SHORT).show()
            return
        }
        val gender = when (binding.radioGroupGender.checkedRadioButtonId) {
            binding.radioMale.id -> "男"
            binding.radioFemale.id -> "女"
            else -> "保密"
        }
        ProfileStore.save(this, UserProfile(
            name = name,
            age = binding.editAge.text.toString().trim().toIntOrNull() ?: 0,
            gender = gender,
            emoji = binding.editEmoji.text.toString().trim().ifBlank { "😀" },
            bio = binding.editBio.text.toString().trim(),
            interests = binding.editInterests.text.toString().trim(),
            school = binding.editSchool.text.toString().trim(),
            work = binding.editWork.text.toString().trim(),
            hometown = binding.editHometown.text.toString().trim(),
            faith = selectedKey(binding.spinnerFaith, ProfileOptions.faithKeys),
            lookingFor = selectedKey(binding.spinnerLookingFor, ProfileOptions.lookingForKeys),
            futurePlan = selectedKey(binding.spinnerFuture, ProfileOptions.futureKeys),
            prompts = promptRows.mapNotNull { row ->
                val answer = row.answer.text.toString().trim()
                if (answer.isBlank() && row.audioB64.isBlank()) null
                else ProfilePrompt(
                    key = selectedKey(row.spinner, ProfileOptions.promptKeys),
                    answer = answer,
                    audioB64 = row.audioB64,
                )
            }.take(UserProfile.MAX_PROMPTS),
            avatarB64 = avatarB64,
        ))
        Toast.makeText(this, R.string.profile_saved, Toast.LENGTH_SHORT).show()
        finish()
    }

    companion object {
        private const val PROMPT_RECORD_LIMIT_MS = 10_000L
    }
}
