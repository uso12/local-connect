package com.localconnect.speedtest

import android.Manifest
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Base64
import android.view.DragEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.localconnect.speedtest.ai.AiAvailability
import com.localconnect.speedtest.ai.AiConsentStore
import com.localconnect.speedtest.ai.AiFailure
import com.localconnect.speedtest.ai.AiGateway
import com.localconnect.speedtest.ai.AiGatewayException
import com.localconnect.speedtest.ai.AiGatewayFactory
import com.localconnect.speedtest.ai.AiOutputLanguage
import com.localconnect.speedtest.ai.AiProfileStudioUi
import com.localconnect.speedtest.ai.AiResult
import com.localconnect.speedtest.ai.AiTask
import com.localconnect.speedtest.ai.AiUsageLedger
import com.localconnect.speedtest.ai.ProfileDraftSelection
import com.localconnect.speedtest.ai.ProfileTone
import com.localconnect.speedtest.databinding.ActivityProfileBinding
import com.localconnect.speedtest.media.VideoTranscoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.localconnect.speedtest.i18n.LocalizedActivity
import com.localconnect.speedtest.i18n.LocaleManager
import com.localconnect.speedtest.model.ProfileOptions
import com.localconnect.speedtest.model.ProfileBlock
import com.localconnect.speedtest.model.ProfileMedia
import com.localconnect.speedtest.model.ProfileMediaStore
import com.localconnect.speedtest.model.ProfilePrompt
import com.localconnect.speedtest.model.ProfileStore
import com.localconnect.speedtest.model.UserProfile
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CancellationException

class ProfileActivity : LocalizedActivity() {

    private lateinit var binding: ActivityProfileBinding
    private lateinit var aiGateway: AiGateway
    private lateinit var aiUsageLedger: AiUsageLedger
    private var avatarB64: String = ""

    // Vitals fields live in a bottom-sheet (sheet_edit_vitals) so the main screen can show clean
    // summary rows. Inflated once and bound here, so load()/save() keep reading/writing them directly.
    private lateinit var vitalsSheetView: View
    private lateinit var editName: EditText
    private lateinit var editAge: EditText
    private lateinit var editEmoji: EditText
    private lateinit var editBio: EditText
    private lateinit var editInterests: EditText
    private lateinit var editSchool: EditText
    private lateinit var editWork: EditText
    private lateinit var editHometown: EditText
    private lateinit var spinnerFaith: Spinner
    private lateinit var spinnerLookingFor: Spinner
    private lateinit var spinnerFuture: Spinner
    private lateinit var radioGroupGender: RadioGroup
    private lateinit var radioMale: RadioButton
    private lateinit var radioFemale: RadioButton
    private lateinit var radioSecret: RadioButton
    private lateinit var imageAvatar: ImageView
    private lateinit var buttonPickPhoto: MaterialButton
    private lateinit var buttonRemovePhoto: MaterialButton
    private var vitalsDialog: com.google.android.material.bottomsheet.BottomSheetDialog? = null

    private val profileBlocks = mutableListOf<EditorBlock>()
    private val promptRows = mutableListOf<PromptRow>()
    private var measuredGridWidth = 0
    private var promptRecorder: MediaRecorder? = null
    private var recordingRow: PromptRow? = null
    private var recordingFile: File? = null
    private var promptPlayer: MediaPlayer? = null
    private var promptPlaybackFile: File? = null
    private var speechRecognizer: SpeechRecognizer? = null
    private var recognizingRow: PromptRow? = null
    private val recordHandler = Handler(Looper.getMainLooper())

    private data class PromptRow(
        val root: View,
        val spinner: Spinner,
        val answer: EditText,
        val recordButton: MaterialButton,
        val playButton: MaterialButton,
        var audioB64: String = "",
    )

    private sealed class EditorBlock {
        data class Prompt(val row: PromptRow) : EditorBlock()
        data class Media(val item: ProfileMedia) : EditorBlock()
    }

    private val audioPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (!granted) Toast.makeText(this, R.string.profile_record_permission, Toast.LENGTH_SHORT).show()
        }

    private val photoPicker =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri == null) return@registerForActivityResult
            // Avatar stays a small inline base64 (bounded ~768px); only the larger photo/video
            // media moves to files.
            val bytes = encodeImageBytes(uri, AVATAR_MAX_SIDE, 86)
            if (bytes == null) {
                Toast.makeText(this, R.string.profile_photo_failed, Toast.LENGTH_SHORT).show()
                return@registerForActivityResult
            }
            avatarB64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
            renderAvatar()
        }

    private val profilePhotoPicker =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri == null) return@registerForActivityResult
            if (countMediaBlocks() >= UserProfile.MAX_MEDIA) {
                Toast.makeText(this, R.string.profile_media_limit, Toast.LENGTH_SHORT).show()
                return@registerForActivityResult
            }
            // Full-res photo goes to a file (streamed later via FILE_CHUNK); only a small thumbnail
            // is inline. Done off the main thread so a large image never blocks/OOMs the UI thread.
            val progress = showBlockingProgress(getString(R.string.profile_photo_processing))
            lifecycleScope.launch {
                val item = buildPhotoMedia(uri)
                runCatching { progress.dismiss() }
                if (item == null) {
                    Toast.makeText(this@ProfileActivity, R.string.profile_photo_failed, Toast.LENGTH_SHORT).show()
                    return@launch
                }
                profileBlocks.add(EditorBlock.Media(item))
                renderProfileBlocks()
            }
        }

    /** Video import quality presets: label resource + (long edge px, H.264 bitrate). */
    private data class VideoQuality(val labelRes: Int, val maxDimension: Int, val bitrate: Int)

    private val videoQualities = listOf(
        VideoQuality(R.string.profile_video_quality_high, 1080, 8_000_000),
        VideoQuality(R.string.profile_video_quality_standard, 720, 4_000_000),
        VideoQuality(R.string.profile_video_quality_light, 480, 2_000_000),
    )

    private val profileVideoPicker =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri == null) return@registerForActivityResult
            if (countMediaBlocks() >= UserProfile.MAX_MEDIA) {
                Toast.makeText(this, R.string.profile_media_limit, Toast.LENGTH_SHORT).show()
                return@registerForActivityResult
            }
            // Let the user pick the transcode quality — media is a streamed file now, so higher
            // bitrates only cost transfer time, not memory.
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.profile_video_quality_title)
                .setItems(videoQualities.map { getString(it.labelRes) }.toTypedArray()) { _, which ->
                    importVideo(uri, videoQualities[which])
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }

    private fun importVideo(uri: Uri, quality: VideoQuality) {
        // Transcode off the main thread into a file. buildVideoMedia never throws; worst case
        // it returns a cover-only item (mediaId blank).
        val progress = showBlockingProgress(getString(R.string.profile_video_compressing))
        lifecycleScope.launch {
            val item = buildVideoMedia(uri, quality.maxDimension, quality.bitrate)
            runCatching { progress.dismiss() }
            if (item == null) {
                Toast.makeText(this@ProfileActivity, R.string.profile_photo_failed, Toast.LENGTH_SHORT).show()
                return@launch
            }
            if (item.mediaId.isBlank()) {
                Toast.makeText(this@ProfileActivity, R.string.profile_video_preview_only, Toast.LENGTH_SHORT).show()
            }
            profileBlocks.add(EditorBlock.Media(item))
            renderProfileBlocks()
        }
    }

    private fun showBlockingProgress(message: String): android.app.Dialog {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(24), dp(24), dp(24), dp(24))
            gravity = android.view.Gravity.CENTER_VERTICAL
            addView(ProgressBar(this@ProfileActivity))
            addView(TextView(this@ProfileActivity).apply {
                text = message
                setPadding(dp(16), 0, 0, 0)
                textSize = 15f
            })
        }
        return MaterialAlertDialogBuilder(this)
            .setView(container)
            .setCancelable(false)
            .show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityProfileBinding.inflate(layoutInflater)
        setContentView(binding.root)
        aiGateway = AiGatewayFactory.create(this)
        aiUsageLedger = AiUsageLedger.get(this)

        vitalsSheetView = layoutInflater.inflate(R.layout.sheet_edit_vitals, binding.root, false)
        editName = vitalsSheetView.findViewById(R.id.editName)
        editAge = vitalsSheetView.findViewById(R.id.editAge)
        editEmoji = vitalsSheetView.findViewById(R.id.editEmoji)
        editBio = vitalsSheetView.findViewById(R.id.editBio)
        editInterests = vitalsSheetView.findViewById(R.id.editInterests)
        editSchool = vitalsSheetView.findViewById(R.id.editSchool)
        editWork = vitalsSheetView.findViewById(R.id.editWork)
        editHometown = vitalsSheetView.findViewById(R.id.editHometown)
        spinnerFaith = vitalsSheetView.findViewById(R.id.spinnerFaith)
        spinnerLookingFor = vitalsSheetView.findViewById(R.id.spinnerLookingFor)
        spinnerFuture = vitalsSheetView.findViewById(R.id.spinnerFuture)
        radioGroupGender = vitalsSheetView.findViewById(R.id.radioGroupGender)
        radioMale = vitalsSheetView.findViewById(R.id.radioMale)
        radioFemale = vitalsSheetView.findViewById(R.id.radioFemale)
        radioSecret = vitalsSheetView.findViewById(R.id.radioSecret)
        imageAvatar = vitalsSheetView.findViewById(R.id.imageAvatar)
        buttonPickPhoto = vitalsSheetView.findViewById(R.id.buttonPickPhoto)
        buttonRemovePhoto = vitalsSheetView.findViewById(R.id.buttonRemovePhoto)
        vitalsSheetView.findViewById<MaterialButton>(R.id.buttonVitalsDone).setOnClickListener { vitalsDialog?.dismiss() }

        val profile = ProfileStore.load(this)
        editName.setText(profile.name)
        if (profile.age > 0) editAge.setText(String.format(Locale.getDefault(), "%d", profile.age))
        editEmoji.setText(profile.emoji)
        editBio.setText(profile.bio)
        editInterests.setText(profile.interests)
        editSchool.setText(profile.school)
        editWork.setText(profile.work)
        editHometown.setText(profile.hometown)
        setupSpinner(
            spinnerFaith,
            ProfileOptions.faithKeys,
            ProfileOptions.faithKeys.map { ProfileOptions.faithLabel(this, it) ?: getString(R.string.choice_unspecified) },
            profile.faith,
        )
        setupSpinner(
            spinnerLookingFor,
            ProfileOptions.lookingForKeys,
            ProfileOptions.lookingForKeys.map {
                ProfileOptions.lookingForLabel(this, it) ?: getString(R.string.choice_unspecified)
            },
            profile.lookingFor,
        )
        setupSpinner(
            spinnerFuture,
            ProfileOptions.futureKeys,
            ProfileOptions.futureKeys.map { ProfileOptions.futureLabel(this, it) ?: getString(R.string.choice_unspecified) },
            profile.futurePlan,
        )
        when (profile.gender) {
            "男" -> radioMale.isChecked = true
            "女" -> radioFemale.isChecked = true
            else -> radioSecret.isChecked = true
        }
        avatarB64 = profile.avatarB64
        profileBlocks.clear()
        profile.orderedBlocks().forEach { block ->
            when (block.kind) {
                ProfileBlock.KIND_MEDIA -> block.media?.let { profileBlocks.add(EditorBlock.Media(it)) }
                else -> block.prompt?.let { profileBlocks.add(EditorBlock.Prompt(createPromptRow(it))) }
            }
        }
        if (profileBlocks.none { it is EditorBlock.Prompt }) {
            profileBlocks.add(EditorBlock.Prompt(createPromptRow(ProfilePrompt())))
        }
        renderAvatar()
        renderProfileBlocks()
        refreshVitalsRows()
        binding.photoGrid.addOnLayoutChangeListener { _, left, _, right, _, _, _, _, _ ->
            val width = right - left
            if (width > 0 && width != measuredGridWidth) {
                measuredGridWidth = width
                renderProfileBlocks()
            }
        }

        buttonPickPhoto.setOnClickListener { photoPicker.launch("image/*") }
        buttonRemovePhoto.setOnClickListener {
            avatarB64 = ""
            renderAvatar()
        }
        binding.rowVitalName.setOnClickListener { showVitalsSheet() }
        binding.rowVitalWork.setOnClickListener { showVitalsSheet() }
        binding.rowVitalCity.setOnClickListener { showVitalsSheet() }
        binding.rowVitalGoal.setOnClickListener { showVitalsSheet() }
        binding.buttonSave.setOnClickListener { save() }
        binding.buttonPreviewProfile.setOnClickListener { previewProfile() }
        binding.buttonDraftWithAi.setOnClickListener { startAiProfileStudio() }
        updateAiAvailability()
        // Bottom tabs: "Me" is the current screen; "Discover" returns to the home.
        binding.tabDiscover.setOnClickListener { finish() }
        binding.tabMe.setOnClickListener { /* already here */ }
    }

    override fun onResume() {
        super.onResume()
        if (::aiGateway.isInitialized) updateAiAvailability()
    }

    private fun startAiProfileStudio() {
        if (binding.buttonDraftWithAi.isEnabled.not()) return
        if (AiConsentStore.hasCloudConsent(this)) {
            showAiProfileInput()
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.ai_consent_title)
            .setMessage(R.string.ai_consent_message)
            .setPositiveButton(R.string.ai_consent_continue) { _, _ ->
                AiConsentStore.setCloudConsent(this, true)
                showAiProfileInput()
            }
            .setNegativeButton(R.string.cancel, null)
            .setNeutralButton(R.string.ai_consent_review_privacy) { _, _ -> showAiPrivacyExplanation() }
            .show()
    }

    private fun showAiPrivacyExplanation() {
        val view = layoutInflater.inflate(R.layout.dialog_ai_privacy, binding.root, false)
        view.findViewById<TextView>(R.id.textAiPrivacyMessage).setText(R.string.ai_privacy_message_off)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.ai_privacy_title)
            .setView(view)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun showAiProfileInput() {
        AiProfileStudioUi.showInput(this) { notes, tone ->
            generateAiProfile(notes, tone)
        }
    }

    private fun generateAiProfile(notes: String, tone: ProfileTone) {
        if (aiGateway.availability() !is AiAvailability.Ready) {
            updateAiAvailability()
            return
        }
        val progress = showBlockingProgress(getString(R.string.ai_profile_generating))
        lifecycleScope.launch {
            try {
                val consumed = withContext(Dispatchers.IO) { aiUsageLedger.tryConsumeProfileDraft() }
                if (!consumed) {
                    runCatching { progress.dismiss() }
                    return@launch
                }
                updateAiAvailability()
                val outputLanguage = AiOutputLanguage.fromLanguageTag(
                    resources.configuration.locales[0].toLanguageTag(),
                )
                val result = aiGateway.complete(AiTask.ProfileDraftTask(notes, tone, outputLanguage))
                val profileResult = result as? AiResult.ProfileDraftResult
                    ?: throw AiGatewayException(AiFailure.INVALID_RESPONSE, "unexpected AI result")
                runCatching { progress.dismiss() }
                AiProfileStudioUi.showResult(this@ProfileActivity, profileResult, ::applyAiProfileSelection)
            } catch (e: CancellationException) {
                runCatching { progress.dismiss() }
                throw e
            } catch (e: AiGatewayException) {
                runCatching { progress.dismiss() }
                Toast.makeText(this@ProfileActivity, aiErrorMessage(e.failure), Toast.LENGTH_LONG).show()
            } catch (_: Exception) {
                runCatching { progress.dismiss() }
                Toast.makeText(this@ProfileActivity, R.string.ai_error_unavailable, Toast.LENGTH_LONG).show()
            } finally {
                updateAiAvailability()
            }
        }
    }

    private fun applyAiProfileSelection(selection: ProfileDraftSelection) {
        selection.bio?.let(editBio::setText)
        selection.interests?.let(editInterests::setText)
        selection.work?.let(editWork::setText)
        selection.school?.let(editSchool::setText)
        selection.hometown?.let(editHometown::setText)
        selection.prompts.forEach { suggestion ->
            val matching = profileBlocks
                .filterIsInstance<EditorBlock.Prompt>()
                .firstOrNull { selectedKey(it.row.spinner, ProfileOptions.promptKeys) == suggestion.key }
            val blank = profileBlocks
                .filterIsInstance<EditorBlock.Prompt>()
                .firstOrNull { it.row.answer.text.toString().isBlank() && it.row.audioB64.isBlank() }
            val target = matching ?: blank ?: if (countPromptBlocks() < UserProfile.MAX_PROMPTS) {
                EditorBlock.Prompt(createPromptRow(ProfilePrompt())).also { profileBlocks.add(it) }
            } else {
                null
            }
            target?.row?.spinner?.setSelection(ProfileOptions.promptKeys.indexOf(suggestion.key).coerceAtLeast(0))
            target?.row?.answer?.setText(suggestion.answer)
        }
        if (selection.prompts.isNotEmpty()) renderProfileBlocks()
        refreshVitalsRows()
        Toast.makeText(this, R.string.ai_profile_applied, Toast.LENGTH_LONG).show()
    }

    private fun updateAiAvailability() {
        val remaining = aiUsageLedger.remainingProfileDrafts()
        val message = when {
            remaining <= 0 -> R.string.ai_profile_quota
            else -> when (val state = aiGateway.availability()) {
                is AiAvailability.Ready -> null
                is AiAvailability.Unavailable -> when (state.reason) {
                    AiFailure.NOT_CONFIGURED -> R.string.ai_profile_not_configured
                    AiFailure.INVALID_CONFIGURATION -> R.string.ai_profile_invalid_config
                    AiFailure.OFFLINE -> R.string.ai_profile_offline
                    else -> R.string.ai_error_unavailable
                }
            }
        }
        binding.buttonDraftWithAi.isEnabled = message == null
        binding.textAiAvailability.text = if (message == null) {
            resources.getQuantityString(R.plurals.ai_profile_ready, remaining, remaining)
        } else {
            getString(message)
        }
    }

    private fun aiErrorMessage(failure: AiFailure): Int = when (failure) {
        AiFailure.RATE_LIMITED, AiFailure.QUOTA_EXHAUSTED -> R.string.ai_error_rate_limited
        AiFailure.INVALID_RESPONSE -> R.string.ai_error_invalid_response
        AiFailure.NETWORK, AiFailure.OFFLINE -> R.string.ai_error_network
        else -> R.string.ai_error_unavailable
    }

    private fun showVitalsSheet() {
        (vitalsSheetView.parent as? ViewGroup)?.removeView(vitalsSheetView)
        val dialog = com.google.android.material.bottomsheet.BottomSheetDialog(this, R.style.Theme_LocalConnect_BottomSheet)
        dialog.setContentView(vitalsSheetView)
        dialog.setOnDismissListener { refreshVitalsRows() }
        vitalsDialog = dialog
        dialog.show()
    }

    private fun refreshVitalsRows() {
        val name = editName.text.toString().trim()
        val age = editAge.text.toString().trim()
        val nameLine = when {
            name.isBlank() -> ""
            age.isBlank() -> name
            else -> "$name · $age"
        }
        setVitalRow(binding.textVitalName, nameLine, R.string.profile_name_hint)
        setVitalRow(binding.textVitalWork, editWork.text.toString().trim(), R.string.profile_work_hint)
        setVitalRow(binding.textVitalCity, editHometown.text.toString().trim(), R.string.profile_hometown_hint)
        val goal = ProfileOptions.lookingForLabel(this, selectedKey(spinnerLookingFor, ProfileOptions.lookingForKeys)) ?: ""
        setVitalRow(binding.textVitalGoal, goal, R.string.profile_looking_for_label)
    }

    private fun setVitalRow(view: TextView, value: String, placeholderRes: Int) {
        if (value.isBlank()) {
            view.text = getString(placeholderRes)
            view.setTextColor(getColor(R.color.grey_3))
        } else {
            view.text = value
            view.setTextColor(getColor(R.color.white_1))
        }
    }

    override fun onDestroy() {
        runCatching { vitalsDialog?.dismiss() }
        stopPromptRecording(save = false)
        promptPlayer?.release()
        promptPlayer = null
        promptPlaybackFile?.delete()
        promptPlaybackFile = null
        speechRecognizer?.destroy()
        speechRecognizer = null
        com.localconnect.speedtest.chat.ProfileCard.cleanupCache(this)
        super.onDestroy()
    }

    private fun renderAvatar() {
        val bmp = UserProfile(avatarB64 = avatarB64).avatarBitmap()
        if (bmp != null) {
            imageAvatar.setImageBitmap(bmp)
        } else {
            imageAvatar.setImageResource(android.R.drawable.ic_menu_camera)
        }
        buttonRemovePhoto.isEnabled = avatarB64.isNotBlank()
    }

    private fun renderProfileBlocks() {
        binding.photoGrid.removeAllViews()
        binding.promptList.removeAllViews()
        promptRows.clear()

        // Photos & videos → 2-column grid; media order = display order, first media = cover.
        val tiles = mutableListOf<View>()
        val mediaBlockIdx = profileBlocks.indices.filter { profileBlocks[it] is EditorBlock.Media }
        mediaBlockIdx.forEachIndexed { pos, blockIndex ->
            val item = (profileBlocks[blockIndex] as EditorBlock.Media).item
            tiles.add(buildPhotoTile(blockIndex, item, isCover = pos == 0))
        }
        if (mediaBlockIdx.size < UserProfile.MAX_MEDIA) tiles.add(buildAddTile())
        packIntoGrid(tiles)

        // Prompts → one card each, then a dashed "add prompt" pill.
        profileBlocks.forEachIndexed { blockIndex, block ->
            if (block is EditorBlock.Prompt) {
                promptRows.add(block.row)
                binding.promptList.addView(buildPromptCard(blockIndex, block.row))
            }
        }
        if (countPromptBlocks() < UserProfile.MAX_PROMPTS) {
            binding.promptList.addView(buildAddPromptPill())
        }
    }

    private val tileWidthPx: Int
        get() {
            val containerWidth = measuredGridWidth.takeIf { it > 0 }
                ?: (resources.displayMetrics.widthPixels - dp(40))
            return (containerWidth - dp(10)) / 2
        }

    private fun packIntoGrid(tiles: List<View>) {
        val tileW = tileWidthPx
        val tileH = tileW * 5 / 4
        var row: LinearLayout? = null
        tiles.forEach { tile ->
            if (row == null || row!!.childCount >= 2) {
                row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                binding.photoGrid.addView(row, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(10) })
            }
            val lp = LinearLayout.LayoutParams(tileW, tileH)
            if (row!!.childCount > 0) lp.marginStart = dp(10)
            row!!.addView(tile, lp)
        }
    }

    private fun buildPhotoTile(blockIndex: Int, item: ProfileMedia, isCover: Boolean): View {
        val tile = FrameLayout(this).apply {
            setBackgroundResource(R.drawable.bg_photo_tile)
            clipToOutline = true
        }
        val image = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(context.getColor(R.color.media_placeholder))
            (decodeMediaBitmap(item) ?: decodeBitmap(item.thumbB64))?.let { setImageBitmap(it) }
        }
        tile.addView(image, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT,
        ))
        if (isCover) {
            val pill = TextView(this).apply {
                text = getString(R.string.profile_cover)
                setBackgroundResource(R.drawable.bg_cover_pill)
                setTextColor(context.getColor(R.color.black_1))
                textSize = 11f
                setPadding(dp(10), dp(3), dp(10), dp(3))
            }
            tile.addView(pill, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                android.view.Gravity.START or android.view.Gravity.TOP,
            ).apply { leftMargin = dp(8); topMargin = dp(8) })
        }
        if (item.kind == ProfileMedia.KIND_VIDEO) {
            val play = TextView(this).apply {
                text = "▶"
                gravity = android.view.Gravity.CENTER
                setTextColor(android.graphics.Color.WHITE)
                textSize = 24f
                setBackgroundColor(context.getColor(R.color.play_overlay))
                alpha = 0.85f
                setOnClickListener { playProfileVideo(item) }
            }
            tile.addView(play, FrameLayout.LayoutParams(dp(48), dp(48), android.view.Gravity.CENTER))
        }
        addDeleteDot(tile, blockIndex)
        tile.setOnClickListener { showMediaTileMenu(blockIndex, item) }
        return tile
    }

    private fun buildAddTile(): View {
        val tile = FrameLayout(this).apply {
            setBackgroundResource(R.drawable.bg_dashed)
            setOnClickListener { chooseMediaToAdd() }
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER
        }
        col.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_plus)
            imageTintList = android.content.res.ColorStateList.valueOf(context.getColor(R.color.grey_1))
        }, LinearLayout.LayoutParams(dp(28), dp(28)))
        col.addView(TextView(this).apply {
            text = getString(R.string.profile_add_media)
            setTextColor(context.getColor(R.color.grey_1))
            textSize = 13f
            setPadding(0, dp(6), 0, 0)
        })
        tile.addView(col, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT,
        ))
        return tile
    }

    private fun buildPromptCard(blockIndex: Int, row: PromptRow): View {
        (row.root.parent as? ViewGroup)?.removeView(row.root)
        val wrapper = FrameLayout(this).apply {
            setBackgroundResource(R.drawable.bg_card)
            setPadding(dp(4), dp(4), dp(4), dp(4))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) }
        }
        wrapper.addView(row.root, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT,
        ))
        addDeleteDot(wrapper, blockIndex)
        return wrapper
    }

    private fun buildAddPromptPill(): View = TextView(this).apply {
        text = getString(R.string.profile_add_prompt)
        gravity = android.view.Gravity.CENTER
        setBackgroundResource(R.drawable.bg_dashed)
        setTextColor(context.getColor(R.color.violet_1))
        textSize = 14f
        setPadding(dp(16), dp(14), dp(16), dp(14))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(10) }
        setOnClickListener { addPrompt() }
    }

    private fun showMediaTileMenu(blockIndex: Int, item: ProfileMedia) {
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        if (item.kind == ProfileMedia.KIND_VIDEO) {
            actions.add(getString(R.string.profile_play_video) to { playProfileVideo(item) })
        }
        actions.add(getString(R.string.profile_set_cover) to { setAsCover(blockIndex) })
        actions.add(getString(R.string.profile_remove_prompt) to { confirmRemoveBlock(blockIndex) })
        MaterialAlertDialogBuilder(this)
            .setItems(actions.map { it.first }.toTypedArray()) { _, which -> actions[which].second() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun setAsCover(blockIndex: Int) {
        val block = profileBlocks.getOrNull(blockIndex) as? EditorBlock.Media ?: return
        val firstMedia = profileBlocks.indexOfFirst { it is EditorBlock.Media }
        if (firstMedia < 0 || firstMedia == blockIndex) return
        profileBlocks.removeAt(blockIndex)
        profileBlocks.add(firstMedia, block)
        renderProfileBlocks()
    }

    private fun chooseMediaToAdd() {
        if (countMediaBlocks() >= UserProfile.MAX_MEDIA) {
            Toast.makeText(this, R.string.profile_media_limit, Toast.LENGTH_SHORT).show()
            return
        }
        MaterialAlertDialogBuilder(this)
            .setItems(arrayOf(getString(R.string.profile_add_photo), getString(R.string.profile_add_video))) { _, which ->
                if (which == 0) profilePhotoPicker.launch("image/*") else profileVideoPicker.launch("video/*")
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun addPrompt() {
        if (countPromptBlocks() >= UserProfile.MAX_PROMPTS) {
            Toast.makeText(this, R.string.profile_prompt_limit, Toast.LENGTH_SHORT).show()
        } else {
            profileBlocks.add(EditorBlock.Prompt(createPromptRow(ProfilePrompt())))
            renderProfileBlocks()
        }
    }

    private fun addDeleteDot(parent: FrameLayout, index: Int) {
        val dot = TextView(this).apply {
            text = "x"
            gravity = android.view.Gravity.CENTER
            setTextColor(context.getColor(R.color.white_2))
            textSize = 16f
            setBackgroundColor(context.getColor(R.color.delete_dot))
            setOnClickListener { confirmRemoveBlock(index) }
        }
        parent.addView(dot, FrameLayout.LayoutParams(dp(30), dp(30), android.view.Gravity.END or android.view.Gravity.TOP).apply {
            topMargin = dp(8)
            rightMargin = dp(8)
        })
    }

    private fun confirmRemoveBlock(index: Int) {
        if (index !in profileBlocks.indices) return
        MaterialAlertDialogBuilder(this)
            .setMessage(R.string.profile_remove_block_confirm)
            .setPositiveButton(R.string.profile_remove_prompt) { _, _ ->
                profileBlocks.removeAt(index)
                renderProfileBlocks()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun countMediaBlocks(): Int = profileBlocks.count { it is EditorBlock.Media }

    private fun countPromptBlocks(): Int = profileBlocks.count { it is EditorBlock.Prompt }

    private fun setupSpinner(spinner: Spinner, keys: List<String>, labels: List<String>, selectedKey: String) {
        spinner.adapter = spinnerAdapter(labels)
        val idx = keys.indexOf(selectedKey).coerceAtLeast(0)
        spinner.setSelection(idx)
    }

    private fun spinnerAdapter(labels: List<String>): ArrayAdapter<String> =
        object : ArrayAdapter<String>(this, android.R.layout.simple_spinner_dropdown_item, labels) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                return super.getView(position, convertView, parent).also {
                    (it as? TextView)?.setTextColor(context.getColor(R.color.white_2))
                }
            }

            override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View {
                return super.getDropDownView(position, convertView, parent).also {
                    it.setBackgroundColor(context.getColor(R.color.black_4))
                    (it as? TextView)?.setTextColor(context.getColor(R.color.white_2))
                }
            }
        }

    private fun selectedKey(spinner: Spinner, keys: List<String>): String =
        keys.getOrElse(spinner.selectedItemPosition) { keys.first() }

    private fun createPromptRow(prompt: ProfilePrompt): PromptRow {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_profile_field)
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        val spinner = Spinner(this).apply {
            setBackgroundResource(R.drawable.bg_profile_canvas)
            setPadding(dp(8), 0, dp(8), 0)
        }
        val promptLabels = ProfileOptions.promptKeys.map { ProfileOptions.promptLabel(this, it) }
        spinner.adapter = spinnerAdapter(promptLabels)
        spinner.setSelection(ProfileOptions.promptKeys.indexOf(prompt.key).coerceAtLeast(0))
        val answer = EditText(this).apply {
            setBackgroundResource(R.drawable.bg_profile_canvas)
            hint = getString(R.string.profile_prompt_answer_hint)
            setHintTextColor(context.getColor(R.color.grey_4))
            setTextColor(context.getColor(R.color.white_2))
            setText(prompt.answer)
            maxLines = 3
            minLines = 1
            setPadding(dp(12), dp(10), dp(12), dp(10))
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
        val play = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = getString(R.string.profile_play_voice)
            isEnabled = prompt.audioB64.isNotBlank()
        }
        controls.addView(record, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        controls.addView(play, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = 8
        })
        root.addView(spinner)
        root.addView(answer)
        root.addView(controls)
        val row = PromptRow(root, spinner, answer, record, play, prompt.audioB64)
        record.setOnClickListener {
            if (recordingRow === row) stopPromptRecording(save = true) else startPromptRecording(row)
        }
        play.setOnClickListener { playPromptAudio(row.audioB64) }
        return row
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
            startPromptSpeechRecognition(row)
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
        stopPromptSpeechRecognition()
        if (save && row != null && file != null && file.exists()) {
            row.audioB64 = Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
            row.recordButton.text = getString(R.string.profile_recorded)
            row.playButton.isEnabled = true
        } else {
            row?.recordButton?.text = if (row.audioB64.isBlank()) {
                getString(R.string.profile_record_prompt)
            } else {
                getString(R.string.profile_recorded)
            }
            row?.playButton?.isEnabled = row?.audioB64?.isNotBlank() == true
        }
        file?.delete()
    }

    private fun startPromptSpeechRecognition(row: PromptRow) {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) return
        runCatching { speechRecognizer?.destroy() }
        recognizingRow = row
        val recognizer = SpeechRecognizer.createSpeechRecognizer(this)
        speechRecognizer = recognizer
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onError(error: Int) = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit

            override fun onPartialResults(partialResults: Bundle?) {
                applySpeechText(partialResults)
            }

            override fun onResults(results: Bundle?) {
                applySpeechText(results)
            }
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, speechLanguageTag())
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, speechLanguageTag())
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        runCatching { recognizer.startListening(intent) }
    }

    private fun speechLanguageTag(): String = when (LocaleManager.currentTag(this)) {
        LocaleManager.ZH -> "zh-CN"
        LocaleManager.EN -> "en-US"
        else -> Locale.getDefault().toLanguageTag()
    }

    private fun applySpeechText(results: Bundle?) {
        val text = results
            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            ?.firstOrNull()
            ?.trim()
            ?: return
        val row = recognizingRow ?: return
        if (text.isNotBlank()) {
            row.answer.setText(text)
            row.answer.setSelection(row.answer.text?.length ?: 0)
        }
    }

    private fun stopPromptSpeechRecognition() {
        val recognizer = speechRecognizer ?: return
        runCatching { recognizer.stopListening() }
        recordHandler.postDelayed({
            if (speechRecognizer === recognizer) {
                runCatching { recognizer.cancel() }
                runCatching { recognizer.destroy() }
                speechRecognizer = null
                recognizingRow = null
            }
        }, 1500)
    }

    private fun playPromptAudio(audioB64: String) {
        if (audioB64.isBlank()) return
        try {
            promptPlayer?.release()
            promptPlaybackFile?.delete()
            val file = File(cacheDir, "profile-self-audio-${System.currentTimeMillis()}.m4a")
            promptPlaybackFile = file
            file.writeBytes(Base64.decode(audioB64, Base64.NO_WRAP))
            promptPlayer = MediaPlayer().apply {
                setDataSource(file.absolutePath)
                setOnCompletionListener {
                    it.release()
                    if (promptPlayer === it) promptPlayer = null
                    file.delete()
                    if (promptPlaybackFile == file) promptPlaybackFile = null
                }
                setOnErrorListener { mp, _, _ ->
                    mp.release()
                    if (promptPlayer === mp) promptPlayer = null
                    file.delete()
                    if (promptPlaybackFile == file) promptPlaybackFile = null
                    true
                }
                prepare()
                start()
            }
        } catch (e: Exception) {
            Toast.makeText(
                this,
                getString(R.string.profile_media_play_failed, e.message ?: e.javaClass.simpleName),
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    /** Decode+downscale a gallery image to JPEG bytes at the given long-edge cap. */
    private fun encodeImageBytes(uri: Uri, maxSidePx: Int, quality: Int): ByteArray? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSidePx) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val raw = contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, opts)
        } ?: return null
        encodeBitmapBytes(raw, maxSidePx, quality)
    } catch (_: Throwable) {
        null
    }

    private fun encodeBitmapBytes(raw: Bitmap, maxSidePx: Int, quality: Int): ByteArray {
        val scale = maxSidePx.toFloat() / maxOf(raw.width, raw.height)
        val bmp = if (scale < 1f) {
            Bitmap.createScaledBitmap(
                raw, (raw.width * scale).toInt(), (raw.height * scale).toInt(), true,
            )
        } else {
            raw
        }
        val baos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, quality, baos)
        return baos.toByteArray()
    }

    private fun encodeBitmapB64(raw: Bitmap, maxSidePx: Int, quality: Int): String =
        Base64.encodeToString(encodeBitmapBytes(raw, maxSidePx, quality), Base64.NO_WRAP)

    /**
     * Build a profile photo block: full-resolution JPEG written to a file (streamed via FILE_CHUNK
     * later), plus a small inline thumbnail for instant/preview display. Never throws.
     */
    private suspend fun buildPhotoMedia(uri: Uri): ProfileMedia? = withContext(Dispatchers.Default) {
        try {
            val fullBytes = encodeImageBytes(uri, PHOTO_FULL_MAX_SIDE, 88) ?: return@withContext null
            val thumbBytes = encodeImageBytes(uri, MEDIA_THUMB_MAX_SIDE, 74) ?: fullBytes
            val mediaId = ProfileMediaStore.saveBytes(this@ProfileActivity, fullBytes)
            val file = ProfileMediaStore.file(this@ProfileActivity, mediaId)
            ProfileMedia(
                kind = ProfileMedia.KIND_PHOTO,
                thumbB64 = Base64.encodeToString(thumbBytes, Base64.NO_WRAP),
                mediaId = mediaId,
                mime = "image/jpeg",
                size = file.length(),
                sha256 = ProfileMediaStore.sha256(file),
                localPath = file.absolutePath,
            )
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Build a profile video block: transcode to a 720p file (streamed via FILE_CHUNK later) plus a
     * cover-frame thumbnail. If transcoding fails, keeps just the cover (mediaId blank). Never throws.
     */
    private suspend fun buildVideoMedia(
        uri: Uri,
        maxDimension: Int = VIDEO_MAX_DIMENSION,
        bitrate: Int = VIDEO_BITRATE,
    ): ProfileMedia? = withContext(Dispatchers.Default) {
        try {
            val retriever = MediaMetadataRetriever()
            retriever.setDataSource(this@ProfileActivity, uri)
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?: 0L
            val frame = retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: retriever.getFrameAtTime()
            runCatching { retriever.release() }
            if (frame == null) return@withContext null
            val thumb = encodeBitmapB64(frame, MEDIA_THUMB_MAX_SIDE, 74)
            val label = "${(durationMs / 1000).coerceAtLeast(1)}s"

            val tmp = File(cacheDir, "profile-transcode-${System.currentTimeMillis()}.mp4")
            val ok = VideoTranscoder.transcode(
                this@ProfileActivity, uri, tmp,
                maxDimension = maxDimension, targetBitrate = bitrate,
            )
            if (!ok || tmp.length() <= 0) {
                runCatching { tmp.delete() }
                return@withContext ProfileMedia(kind = ProfileMedia.KIND_VIDEO, thumbB64 = thumb, label = label)
            }
            val mediaId = ProfileMediaStore.saveFile(this@ProfileActivity, tmp)
            val file = ProfileMediaStore.file(this@ProfileActivity, mediaId)
            ProfileMedia(
                kind = ProfileMedia.KIND_VIDEO,
                thumbB64 = thumb,
                mediaId = mediaId,
                mime = "video/mp4",
                size = file.length(),
                sha256 = ProfileMediaStore.sha256(file),
                label = label,
                localPath = file.absolutePath,
            )
        } catch (_: Throwable) {
            null
        }
    }

    private fun playProfileVideo(item: ProfileMedia) {
        val path = item.localPath.ifBlank { item.mediaId.takeIf { it.isNotBlank() }?.let { ProfileMediaStore.file(this, it).absolutePath } ?: "" }
        val file = path.takeIf { it.isNotBlank() }?.let { File(it) }
        if (file == null || !file.exists() || file.length() == 0L) {
            Toast.makeText(this, R.string.profile_video_not_stored, Toast.LENGTH_SHORT).show()
            return
        }
        com.localconnect.speedtest.chat.ProfileCard.playVideoFile(this, file)
    }

    private fun decodeBitmap(b64: String): Bitmap? = try {
        if (b64.isBlank()) null else {
            val bytes = Base64.decode(b64, Base64.NO_WRAP)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }
    } catch (_: Throwable) {
        null
    }

    /** Decode a media item's full file (sampled) for the editor grid; null if no file yet. */
    private fun decodeMediaBitmap(item: ProfileMedia): Bitmap? {
        val path = item.localPath.ifBlank {
            item.mediaId.takeIf { it.isNotBlank() }?.let { ProfileMediaStore.file(this, it).absolutePath } ?: ""
        }
        if (path.isBlank()) return null
        val file = File(path)
        if (!file.exists() || file.length() == 0L) return null
        // Photos decode; videos have no still frame in the file, use the thumbnail instead.
        if (item.kind == ProfileMedia.KIND_VIDEO) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 1080) sample *= 2
            BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
        } catch (_: Throwable) {
            null
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun save() {
        stopPromptRecording(save = true)
        val profile = buildCurrentProfile() ?: return
        ProfileStore.save(this, profile)
        Toast.makeText(this, R.string.profile_saved, Toast.LENGTH_SHORT).show()
        finish()
    }

    private fun previewProfile() {
        stopPromptRecording(save = true)
        val profile = buildCurrentProfile() ?: return
        startActivity(Intent(this, PeerDetailActivity::class.java).apply {
            putExtra(PeerDetailActivity.EXTRA_PROFILE_JSON, profile.toJson())
        })
    }

    private fun buildCurrentProfile(): UserProfile? {
        val name = editName.text.toString().trim()
        if (name.isEmpty()) {
            Toast.makeText(this, R.string.profile_name_required, Toast.LENGTH_SHORT).show()
            return null
        }
        val gender = when (radioGroupGender.checkedRadioButtonId) {
            radioMale.id -> "男"
            radioFemale.id -> "女"
            else -> "保密"
        }
        val savedPrompts = mutableListOf<ProfilePrompt>()
        val savedMedia = mutableListOf<ProfileMedia>()
        val savedBlocks = mutableListOf<ProfileBlock>()
        profileBlocks.forEach { block ->
            when (block) {
                is EditorBlock.Media -> {
                    if (savedMedia.size < UserProfile.MAX_MEDIA) {
                        savedMedia.add(block.item)
                        savedBlocks.add(ProfileBlock(kind = ProfileBlock.KIND_MEDIA, media = block.item))
                    }
                }
                is EditorBlock.Prompt -> {
                    val answer = block.row.answer.text.toString().trim()
                    if ((answer.isNotBlank() || block.row.audioB64.isNotBlank()) && savedPrompts.size < UserProfile.MAX_PROMPTS) {
                        val prompt = ProfilePrompt(
                            key = selectedKey(block.row.spinner, ProfileOptions.promptKeys),
                            answer = answer,
                            audioB64 = block.row.audioB64,
                        )
                        savedPrompts.add(prompt)
                        savedBlocks.add(ProfileBlock(kind = ProfileBlock.KIND_PROMPT, prompt = prompt))
                    }
                }
            }
        }
        return UserProfile(
            name = name,
            age = editAge.text.toString().trim().toIntOrNull() ?: 0,
            gender = gender,
            emoji = editEmoji.text.toString().trim().ifBlank { "😀" },
            bio = editBio.text.toString().trim(),
            interests = editInterests.text.toString().trim(),
            school = editSchool.text.toString().trim(),
            work = editWork.text.toString().trim(),
            hometown = editHometown.text.toString().trim(),
            faith = selectedKey(spinnerFaith, ProfileOptions.faithKeys),
            lookingFor = selectedKey(spinnerLookingFor, ProfileOptions.lookingForKeys),
            futurePlan = selectedKey(spinnerFuture, ProfileOptions.futureKeys),
            prompts = savedPrompts,
            media = savedMedia,
            blocks = savedBlocks,
            avatarB64 = avatarB64,
        )
    }

    companion object {
        private const val PROMPT_RECORD_LIMIT_MS = 10_000L
        private const val AVATAR_MAX_SIDE = 768

        // Photos are stored full-res as files now (not base64-in-JSON), so we can keep them large.
        private const val PHOTO_FULL_MAX_SIDE = 1600
        // Small inline thumbnail carried in the profile JSON for instant/preview display.
        private const val MEDIA_THUMB_MAX_SIDE = 240

        // Video transcode target — relaxed now that video is a streamed file, not base64 in memory.
        private const val VIDEO_MAX_DIMENSION = 720
        private const val VIDEO_BITRATE = 4_000_000
    }
}
