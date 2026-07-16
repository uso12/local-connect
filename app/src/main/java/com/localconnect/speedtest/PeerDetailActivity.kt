package com.localconnect.speedtest

import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.content.res.AppCompatResources
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.localconnect.speedtest.chat.ProfileCard
import com.localconnect.speedtest.databinding.ActivityPeerDetailBinding
import com.localconnect.speedtest.i18n.LocalizedActivity
import com.localconnect.speedtest.i18n.localizedGender
import com.localconnect.speedtest.model.ProfileBlock
import com.localconnect.speedtest.model.ProfileMedia
import com.localconnect.speedtest.model.ProfileOptions
import com.localconnect.speedtest.model.ProfilePrompt
import com.localconnect.speedtest.model.UserProfile
import java.io.File
import java.util.Locale

/** High-fidelity full-screen peer profile used for outgoing preview and incoming consent. */
class PeerDetailActivity : LocalizedActivity() {

    private lateinit var binding: ActivityPeerDetailBinding
    private var profileJson: String? = null
    private var extraMeta: String? = null
    private var profileUpdateId: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPeerDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)

        profileJson = intent.getStringExtra(EXTRA_PROFILE_JSON)
        extraMeta = intent.getStringExtra(EXTRA_META)
        profileUpdateId = intent.getStringExtra(EXTRA_PROFILE_UPDATE_ID)
        renderProfile(profileJson, loading = profileUpdateId != null)

        binding.buttonBack.setOnClickListener { finish() }
        binding.buttonSkip.setOnClickListener { finish() }
        binding.buttonConnect.apply {
            if (intent.getBooleanExtra(EXTRA_ACCEPT, false)) setText(R.string.peer_accept)
            setOnClickListener {
                setResult(RESULT_OK)
                finish()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        profileUpdateId?.let { requestId ->
            val observing = PeerProfileUpdateBus.observe(requestId) { state ->
                runOnUiThread {
                    profileJson = state.profileJson
                    renderProfile(profileJson, state.loading)
                }
            }
            if (!observing) renderProfile(profileJson, loading = false)
        }
    }

    override fun onStop() {
        profileUpdateId?.let(PeerProfileUpdateBus::removeObserver)
        super.onStop()
    }

    private fun renderProfile(json: String?, loading: Boolean) {
        val profile = json?.let { runCatching { UserProfile.fromJson(it) }.getOrNull() }
        binding.peerProfileProgress.visibility = if (loading) View.VISIBLE else View.GONE
        binding.textPeerUnavailable.visibility = if (profile == null && !loading) View.VISIBLE else View.GONE
        binding.textPeerName.text = profile?.displayName() ?: getString(R.string.profile_unknown_user)
        binding.textPeerHeroMeta.text = listOfNotNull(
            profile?.gender?.takeIf { it.isNotBlank() }?.let { localizedGender(it) },
            extraMeta?.takeIf { it.isNotBlank() },
            getString(R.string.peer_nearby).takeIf { extraMeta.isNullOrBlank() },
        ).joinToString(" · ")
        binding.textPeerAbout.text = profile?.bio?.takeIf { it.isNotBlank() }
            ?: getString(if (loading) R.string.peer_profile_loading else R.string.profile_empty_bio)

        val hero = profile?.heroBitmap()
        if (hero != null) {
            binding.imagePeerHero.setImageBitmap(hero)
            binding.imagePeerHero.visibility = View.VISIBLE
            binding.textPeerHeroEmoji.visibility = View.GONE
        } else {
            binding.imagePeerHero.setImageDrawable(null)
            binding.imagePeerHero.visibility = View.INVISIBLE
            binding.textPeerHeroEmoji.text = profile?.emoji?.ifBlank { null }
                ?: getString(R.string.placeholder_unknown_emoji)
            binding.textPeerHeroEmoji.visibility = View.VISIBLE
        }

        renderChips(profile)
        renderContentFlow(profile)
    }

    private fun renderChips(profile: UserProfile?) {
        binding.peerChips.removeAllViews()
        val chips = profile?.let {
            listOfNotNull(
                it.work.takeIf(String::isNotBlank)?.let { value -> R.drawable.ic_wrench to value },
                it.school.takeIf(String::isNotBlank)?.let { value -> R.drawable.ic_user to value },
                it.hometown.takeIf(String::isNotBlank)?.let { value -> R.drawable.ic_map_pin to value },
                it.interests.takeIf(String::isNotBlank)?.let { value -> R.drawable.ic_heart to value },
            )
        }.orEmpty()
        binding.peerChipScroll.visibility = if (chips.isEmpty()) View.GONE else View.VISIBLE
        chips.forEach { (icon, label) ->
            binding.peerChips.addView(Chip(this).apply {
                text = label
                isClickable = false
                isCheckable = false
                chipIcon = AppCompatResources.getDrawable(this@PeerDetailActivity, icon)
                chipIconTint = ColorStateList.valueOf(getColor(R.color.grey_1))
                isChipIconVisible = true
                chipBackgroundColor = ColorStateList.valueOf(getColor(R.color.black_2))
                chipStrokeColor = ColorStateList.valueOf(getColor(R.color.line_2))
                chipStrokeWidth = dp(1).toFloat()
                setTextColor(getColor(R.color.grey_1))
                textSize = 13f
            })
        }
    }

    private fun renderContentFlow(profile: UserProfile?) {
        binding.peerContentFlow.removeAllViews()
        if (profile == null) return
        val visible = profile.orderedBlocks().filter {
            when (it.kind) {
                ProfileBlock.KIND_MEDIA -> it.media != null
                else -> it.prompt?.let { p -> p.answer.isNotBlank() || p.audioB64.isNotBlank() } == true
            }
        }
        val heroBlock = if (profile.avatarBitmap() == null) {
            visible.firstOrNull { it.media?.let(::mediaBitmap) != null }
        } else {
            null
        }
        visible.forEach { block ->
            if (block === heroBlock) return@forEach
            when (block.kind) {
                ProfileBlock.KIND_MEDIA -> block.media?.let(::addMediaBlock)
                else -> block.prompt?.let(::addPromptBlock)
            }
        }
    }

    private fun addPromptBlock(prompt: ProfilePrompt) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBackground(R.color.black_2, R.color.line_2, 20)
            setPadding(dp(18), dp(17), dp(18), dp(18))
        }
        card.addView(TextView(this).apply {
            text = ProfileOptions.promptLabel(this@PeerDetailActivity, prompt.key)
                .uppercase(Locale.getDefault())
            setTextColor(getColor(R.color.violet_1))
            textSize = 11f
            letterSpacing = 0.08f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        if (prompt.answer.isNotBlank()) {
            card.addView(TextView(this).apply {
                text = prompt.answer
                setTextColor(getColor(R.color.white_1))
                textSize = 17f
                setLineSpacing(0f, 1.35f)
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(9) })
        }
        if (prompt.audioB64.isNotBlank()) {
            card.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                setText(R.string.profile_play_voice)
                setOnClickListener { ProfileCard.playPromptAudio(this@PeerDetailActivity, prompt.audioB64) }
            })
        }
        binding.peerContentFlow.addView(card, flowParams())
    }

    private fun addMediaBlock(item: ProfileMedia) {
        val frame = FrameLayout(this).apply {
            background = roundedBackground(R.color.media_placeholder, R.color.line_2, 16)
            clipToOutline = true
        }
        val bitmap = mediaBitmap(item)
        frame.addView(ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            contentDescription = getString(
                if (item.kind == ProfileMedia.KIND_VIDEO) R.string.profile_play_video
                else R.string.profile_media_photo,
            )
            if (bitmap != null) setImageBitmap(bitmap)
        }, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        ))
        if (item.kind == ProfileMedia.KIND_VIDEO) {
            val hasFile = item.localPath.isNotBlank() && File(item.localPath).let { it.exists() && it.length() > 0 }
            frame.addView(ImageView(this).apply {
                setImageResource(R.drawable.ic_play)
                imageTintList = ColorStateList.valueOf(getColor(R.color.white_1))
                background = AppCompatResources.getDrawable(this@PeerDetailActivity, R.drawable.bg_circle_icon)
                contentDescription = getString(
                    if (hasFile) R.string.profile_play_video else R.string.profile_video_pending_label,
                )
                setPadding(dp(12), dp(12), dp(12), dp(12))
            }, FrameLayout.LayoutParams(dp(48), dp(48), android.view.Gravity.CENTER))
            frame.setOnClickListener {
                val file = item.localPath.takeIf(String::isNotBlank)?.let(::File)
                if (file?.exists() == true && file.length() > 0) {
                    ProfileCard.playVideoFile(this, file)
                } else {
                    Toast.makeText(this, R.string.profile_video_pending_transfer, Toast.LENGTH_SHORT).show()
                }
            }
        }
        binding.peerContentFlow.addView(frame, flowParams(height = 238))
    }

    private fun flowParams(height: Int = ViewGroup.LayoutParams.WRAP_CONTENT) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, if (height > 0) dp(height) else height).apply {
            bottomMargin = dp(16)
        }

    private fun roundedBackground(fill: Int, stroke: Int, radiusDp: Int) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(radiusDp).toFloat()
        setColor(getColor(fill))
        setStroke(dp(1), getColor(stroke))
    }

    private fun UserProfile.displayName(): String = when {
        name.isBlank() -> getString(R.string.profile_unknown_user)
        age > 0 -> getString(R.string.peer_name_age, name, age)
        else -> name
    }

    private fun UserProfile.heroBitmap(): Bitmap? = avatarBitmap()
        ?: orderedBlocks().mapNotNull { it.media?.let(::mediaBitmap) }.firstOrNull()

    private fun mediaBitmap(item: ProfileMedia): Bitmap? {
        if (item.kind == ProfileMedia.KIND_PHOTO && item.localPath.isNotBlank()) {
            File(item.localPath).takeIf { it.exists() && it.length() > 0 }
                ?.let { ProfileCard.decodeSampledFile(it, 1080) }
                ?.let { return it }
        }
        return decodeBitmap(item.thumbB64)
    }

    private fun decodeBitmap(base64: String): Bitmap? = runCatching {
        if (base64.isBlank()) return null
        val bytes = Base64.decode(base64, Base64.NO_WRAP)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }.getOrNull()

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        if (!isChangingConfigurations) profileUpdateId?.let(PeerProfileUpdateBus::clear)
        ProfileCard.cleanupCache(this)
        super.onDestroy()
    }

    companion object {
        const val EXTRA_PROFILE_JSON = "profileJson"
        const val EXTRA_META = "meta"
        const val EXTRA_ACCEPT = "acceptMode"
        const val EXTRA_PROFILE_UPDATE_ID = "profileUpdateId"
    }
}
