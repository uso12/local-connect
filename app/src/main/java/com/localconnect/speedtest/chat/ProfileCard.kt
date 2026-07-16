package com.localconnect.speedtest.chat

import android.app.Activity
import android.app.Dialog
import android.media.MediaPlayer
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.MediaController
import android.widget.TextView
import android.widget.VideoView
import androidx.core.content.FileProvider
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.CircularProgressIndicator
import com.localconnect.speedtest.R
import com.localconnect.speedtest.i18n.localizedGender
import com.localconnect.speedtest.model.ProfileBlock
import com.localconnect.speedtest.model.ProfileMedia
import com.localconnect.speedtest.model.ProfileOptions
import com.localconnect.speedtest.model.ProfilePrompt
import com.localconnect.speedtest.model.UserProfile
import java.io.File

/** 把资料填进 dialog_profile_preview 布局，供"加入前预览"和"进聊天邀请"两处复用。 */
object ProfileCard {

    fun build(activity: Activity, profile: UserProfile?, extraMeta: String?, loadProgress: Int = 100): View {
        val parent = activity.findViewById<ViewGroup>(android.R.id.content)
        val view = activity.layoutInflater.inflate(R.layout.dialog_profile_preview, parent, false)
        val avatar = view.findViewById<ImageView>(R.id.dialogAvatar)
        val emoji = view.findViewById<TextView>(R.id.dialogEmoji)
        val progress = view.findViewById<CircularProgressIndicator>(R.id.dialogLoadProgress)
        val name = view.findViewById<TextView>(R.id.dialogName)
        val meta = view.findViewById<TextView>(R.id.dialogMeta)
        val bio = view.findViewById<TextView>(R.id.dialogBio)
        val mediaTitle = view.findViewById<TextView>(R.id.dialogMediaTitle)
        val media = view.findViewById<LinearLayout>(R.id.dialogMedia)
        val basicsTitle = view.findViewById<TextView>(R.id.dialogBasicsTitle)
        val basics = view.findViewById<TextView>(R.id.dialogBasics)
        val promptsTitle = view.findViewById<TextView>(R.id.dialogPromptsTitle)
        val prompts = view.findViewById<LinearLayout>(R.id.dialogPrompts)
        progress.isIndeterminate = loadProgress < 0
        if (loadProgress >= 0) progress.progress = loadProgress.coerceIn(0, 100)
        progress.visibility = if (loadProgress >= 100) View.GONE else View.VISIBLE

        val bmp = profile?.avatarBitmap() ?: profile?.orderedBlocks()
            ?.mapNotNull { it.media?.let(::mediaBitmap) }
            ?.firstOrNull()
        if (bmp != null) {
            avatar.setImageBitmap(bmp)
            avatar.visibility = View.VISIBLE
            emoji.visibility = View.GONE
        } else {
            avatar.visibility = View.VISIBLE
            avatar.setImageDrawable(null)
            avatar.setBackgroundColor(activity.getColor(R.color.media_placeholder))
            emoji.visibility = View.GONE
        }
        name.text = when {
            profile == null || profile.name.isBlank() -> activity.getString(R.string.profile_unknown_user)
            profile.age > 0 -> "${profile.name} · ${profile.age}"
            else -> profile.name
        }
        meta.text = listOfNotNull(
            profile?.gender?.ifBlank { null }?.let { activity.localizedGender(it) },
            profile?.interests?.ifBlank { null },
            extraMeta?.ifBlank { null },
        ).joinToString(" · ")
        val bioText = profile?.bio?.ifBlank { null }
        bio.text = bioText ?: activity.getString(R.string.profile_empty_bio)
        bio.visibility = if (bioText == null && profile != null) View.GONE else View.VISIBLE

        renderBlocks(activity, profile?.orderedBlocks().orEmpty(), mediaTitle, media)

        val detailLines = profile?.detailLines(activity).orEmpty()
        basics.text = detailLines.joinToString("\n")
        basicsTitle.visibility = if (detailLines.isEmpty()) View.GONE else View.VISIBLE
        basics.visibility = if (detailLines.isEmpty()) View.GONE else View.VISIBLE

        promptsTitle.visibility = View.GONE
        prompts.visibility = View.GONE
        return view
    }

    private fun renderBlocks(
        activity: Activity,
        items: List<ProfileBlock>,
        title: TextView,
        container: LinearLayout,
    ) {
        container.removeAllViews()
        val visibleItems = items.filter {
            when (it.kind) {
                ProfileBlock.KIND_MEDIA -> it.media != null
                else -> it.prompt?.let { prompt -> prompt.answer.isNotBlank() || prompt.audioB64.isNotBlank() } == true
            }
        }
        title.text = activity.getString(R.string.profile_blocks_title)
        title.visibility = if (visibleItems.isEmpty()) View.GONE else View.VISIBLE
        container.visibility = if (visibleItems.isEmpty()) View.GONE else View.VISIBLE
        visibleItems.forEach { block ->
            when (block.kind) {
                ProfileBlock.KIND_MEDIA -> block.media?.let { renderMediaItem(activity, it, container) }
                else -> block.prompt?.let { renderPromptItem(activity, it, container) }
            }
        }
    }

    private fun renderMediaItem(activity: Activity, item: ProfileMedia, container: LinearLayout) {
        val image = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(context.getColor(R.color.media_placeholder))
            // Full-res photo file if it has arrived, otherwise the inline thumbnail placeholder.
            mediaBitmap(item)?.let { setImageBitmap(it) }
        }
        container.addView(
            image,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(activity, 180),
            ).apply { topMargin = dp(activity, 8) },
        )
        val label = TextView(activity).apply {
            text = when (item.kind) {
                ProfileMedia.KIND_VIDEO -> activity.getString(R.string.profile_media_video, item.label)
                else -> activity.getString(R.string.profile_media_photo)
            }
            textSize = 14f
        }
        container.addView(label)
        if (item.kind == ProfileMedia.KIND_VIDEO) {
            image.setOnClickListener { playOrToast(activity, item) }
            val play = MaterialButton(activity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                // A peer video that exists (mediaId set) but hasn't streamed over yet gets an
                // honest "loads after entering chat" label instead of a play button that fails.
                text = activity.getString(
                    if (mediaFile(item) == null && item.mediaId.isNotBlank()) {
                        R.string.profile_video_pending_label
                    } else {
                        R.string.profile_play_video
                    },
                )
                setOnClickListener { playOrToast(activity, item) }
            }
            container.addView(play)
        }
    }

    private fun playOrToast(activity: Activity, item: ProfileMedia) {
        val file = mediaFile(item)
        val message = when {
            file != null -> {
                playVideoFile(activity, file)
                return
            }
            // The sender DID store this video (descriptor has a mediaId) — it just hasn't been
            // streamed to this device yet. Full media only transfers over the chat FILE_CHUNK
            // path, so from the pre-chat invite/preview dialog this is "not yet", not "never".
            item.mediaId.isNotBlank() -> R.string.profile_video_pending_transfer
            else -> R.string.profile_video_not_stored
        }
        android.widget.Toast.makeText(activity, activity.getString(message), android.widget.Toast.LENGTH_SHORT).show()
    }

    /** Resolve a media item's full file from its runtime localPath (owner or received peer file). */
    private fun mediaFile(item: ProfileMedia): File? =
        item.localPath.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.exists() && it.length() > 0 }

    /** Bitmap for a media item: decode the full photo file if present, else the inline thumbnail. */
    private fun mediaBitmap(item: ProfileMedia): android.graphics.Bitmap? {
        if (item.kind == ProfileMedia.KIND_PHOTO) {
            mediaFile(item)?.let { f ->
                decodeSampledFile(f, 720)?.let { return it }
            }
        }
        return decodeBitmap(item.thumbB64)
    }

    /**
     * Decode a photo file downsampled near the display size — full 1600px files decoded raw on
     * the UI thread cost ~10MB each and jank/OOM with several media items on one card.
     */
    fun decodeSampledFile(f: File, maxSide: Int): android.graphics.Bitmap? = runCatching {
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(f.absolutePath, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
        android.graphics.BitmapFactory.decodeFile(
            f.absolutePath,
            android.graphics.BitmapFactory.Options().apply { inSampleSize = sample },
        )
    }.getOrNull()

    private fun renderPromptItem(activity: Activity, prompt: ProfilePrompt, container: LinearLayout) {
            val block = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(activity, 8), 0, dp(activity, 8))
            }
            block.addView(TextView(activity).apply {
                text = ProfileOptions.promptLabel(activity, prompt.key)
                setTextColor(context.getColor(R.color.violet_1))
                textSize = 17f
            })
            if (prompt.answer.isNotBlank()) {
                block.addView(TextView(activity).apply {
                    text = prompt.answer
                    setTextColor(context.getColor(R.color.white_2))
                    textSize = 15f
                })
            }
            if (prompt.audioB64.isNotBlank()) {
                block.addView(MaterialButton(activity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    text = activity.getString(R.string.profile_play_voice)
                    setOnClickListener { playPromptAudio(activity, prompt.audioB64) }
                })
            }
            container.addView(block)
    }

    /**
     * Preview/prompt playback files (profile-audio and profile-video temp clips) live here
     * instead of flat cacheDir root, so callers can sweep them on teardown via [cleanupCache]
     * — this is reachable both from inside a chat session and from a pre-join BLE preview
     * dialog, so it can't ride along with ChatActivity's own per-session cache directory.
     */
    private fun previewCacheDir(activity: Activity): File =
        File(activity.cacheDir, "profile-preview").apply { mkdirs() }

    /** Call from onDestroy() of any Activity that may have shown a profile preview/dialog. */
    fun cleanupCache(activity: Activity) {
        runCatching { previewCacheDir(activity).deleteRecursively() }
    }

    internal fun playPromptAudio(activity: Activity, b64: String) {
        var file: File? = null
        try {
            val f = File(previewCacheDir(activity), "profile-audio-${System.currentTimeMillis()}.m4a")
            file = f
            f.writeBytes(Base64.decode(b64, Base64.NO_WRAP))
            MediaPlayer().apply {
                setDataSource(f.absolutePath)
                setOnCompletionListener {
                    it.release()
                    f.delete()
                }
                setOnErrorListener { mp, _, _ ->
                    mp.release()
                    f.delete()
                    true
                }
                prepare()
                start()
            }
        } catch (e: Exception) {
            file?.delete()
            android.widget.Toast.makeText(
                activity,
                activity.getString(R.string.profile_media_play_failed, e.message ?: e.javaClass.simpleName),
                android.widget.Toast.LENGTH_SHORT,
            ).show()
        }
    }

    /**
     * Play a video file through a FileProvider content:// URI (MediaPlayer's mediaserver process
     * can't read a private file path directly on some OEMs). Falls back to the system player on a
     * VideoView codec error. Public so both the profile editor and the chat profile card reuse the
     * exact same working playback path. Does NOT delete the source file (it's owned elsewhere).
     */
    fun playVideoFile(activity: Activity, f: File) {
        if (!f.exists() || f.length() == 0L) {
            android.widget.Toast.makeText(
                activity,
                activity.getString(R.string.profile_video_not_stored),
                android.widget.Toast.LENGTH_SHORT,
            ).show()
            return
        }
        try {
            // Fullscreen player: the old 60%-height dialog window left the MediaController anchored
            // to a small floating window (controls showed up bottom-right, off-center).
            val dialog = Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
            val root = android.widget.FrameLayout(activity).apply {
                setBackgroundColor(android.graphics.Color.BLACK)
            }
            val video = VideoView(activity)
            root.addView(
                video,
                android.widget.FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    android.view.Gravity.CENTER,
                ),
            )
            val density = activity.resources.displayMetrics.density
            val close = android.widget.TextView(activity).apply {
                text = "✕"
                textSize = 22f
                setTextColor(android.graphics.Color.WHITE)
                val pad = (12 * density).toInt()
                setPadding(pad, pad, pad, pad)
                setOnClickListener { dialog.dismiss() }
            }
            root.addView(
                close,
                android.widget.FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    android.view.Gravity.TOP or android.view.Gravity.END,
                ).apply { topMargin = (8 * density).toInt(); rightMargin = (8 * density).toInt() },
            )
            dialog.setContentView(
                root,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
            val controller = MediaController(activity)
            val uri = FileProvider.getUriForFile(
                activity,
                "${activity.packageName}.fileprovider",
                f,
            )
            controller.setAnchorView(root)
            video.setMediaController(controller)
            video.setVideoURI(uri)
            video.setOnPreparedListener {
                controller.show(0)
                video.start()
            }
            video.setOnCompletionListener {
                // Don't auto-close: rewind and pause so short clips can still be scrubbed/replayed.
                video.seekTo(1)
                video.pause()
                controller.show(0)
            }
            video.setOnErrorListener { _, what, extra ->
                dialog.dismiss()
                // VideoView's built-in player is codec-limited on many OEMs; hand the same
                // content:// URI to the system video player, which handles far more formats.
                if (!openInSystemPlayer(activity, uri)) {
                    android.widget.Toast.makeText(
                        activity,
                        activity.getString(R.string.profile_media_play_failed, "$what/$extra"),
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }
                true
            }
            dialog.setOnDismissListener { video.stopPlayback() }
            dialog.show()
        } catch (e: Exception) {
            android.widget.Toast.makeText(
                activity,
                activity.getString(R.string.profile_media_play_failed, e.message ?: e.javaClass.simpleName),
                android.widget.Toast.LENGTH_SHORT,
            ).show()
        }
    }

    /** Hand a playable content:// URI to the system video player. Returns false if nothing can handle it. */
    fun openInSystemPlayer(activity: Activity, uri: android.net.Uri): Boolean = runCatching {
        val view = android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "video/*")
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        activity.startActivity(view)
        true
    }.getOrDefault(false)

    private fun decodeBitmap(b64: String): android.graphics.Bitmap? = try {
        val bytes = Base64.decode(b64, Base64.NO_WRAP)
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    } catch (_: Exception) {
        null
    }

    private fun dp(activity: Activity, value: Int): Int =
        (value * activity.resources.displayMetrics.density).toInt()
}
