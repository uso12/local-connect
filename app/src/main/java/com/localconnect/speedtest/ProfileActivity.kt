package com.localconnect.speedtest

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.util.Base64
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import com.localconnect.speedtest.databinding.ActivityProfileBinding
import com.localconnect.speedtest.i18n.LocalizedActivity
import com.localconnect.speedtest.model.ProfileStore
import com.localconnect.speedtest.model.UserProfile
import java.io.ByteArrayOutputStream

class ProfileActivity : LocalizedActivity() {

    private lateinit var binding: ActivityProfileBinding
    private var avatarB64: String = ""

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
        when (profile.gender) {
            "男" -> binding.radioMale.isChecked = true
            "女" -> binding.radioFemale.isChecked = true
            else -> binding.radioSecret.isChecked = true
        }
        avatarB64 = profile.avatarB64
        renderAvatar()

        binding.buttonPickPhoto.setOnClickListener { photoPicker.launch("image/*") }
        binding.buttonRemovePhoto.setOnClickListener {
            avatarB64 = ""
            renderAvatar()
        }
        binding.buttonSave.setOnClickListener { save() }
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
            avatarB64 = avatarB64,
        ))
        Toast.makeText(this, R.string.profile_saved, Toast.LENGTH_SHORT).show()
        finish()
    }
}
