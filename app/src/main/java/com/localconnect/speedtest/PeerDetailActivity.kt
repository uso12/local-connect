package com.localconnect.speedtest

import android.os.Bundle
import android.widget.ImageButton
import android.widget.LinearLayout
import com.google.android.material.button.MaterialButton
import com.localconnect.speedtest.chat.ProfileCard
import com.localconnect.speedtest.i18n.LocalizedActivity
import com.localconnect.speedtest.model.UserProfile

/**
 * Full-screen peer profile (replaces the pre-join AlertDialog). Reuses [ProfileCard] to render the
 * body, adds a floating back button and a skip / "make a connection" action bar. Returns
 * RESULT_OK when the user chooses to connect; the caller then performs the actual join.
 */
class PeerDetailActivity : LocalizedActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_peer_detail)

        val json = intent.getStringExtra(EXTRA_PROFILE_JSON)
        val extraMeta = intent.getStringExtra(EXTRA_META)
        val profile = json?.let { UserProfile.fromJson(it) }

        findViewById<LinearLayout>(R.id.peerDetailContainer)
            .addView(ProfileCard.build(this, profile, extraMeta))

        findViewById<ImageButton>(R.id.buttonBack).setOnClickListener { finish() }
        findViewById<ImageButton>(R.id.buttonSkip).setOnClickListener { finish() }
        findViewById<MaterialButton>(R.id.buttonConnect).apply {
            // Accept mode: this screen is the consent gate for an INCOMING connection request.
            if (intent.getBooleanExtra(EXTRA_ACCEPT, false)) setText(R.string.peer_accept)
            setOnClickListener {
                setResult(RESULT_OK)
                finish()
            }
        }
    }

    override fun onDestroy() {
        ProfileCard.cleanupCache(this)
        super.onDestroy()
    }

    companion object {
        const val EXTRA_PROFILE_JSON = "profileJson"
        const val EXTRA_META = "meta"

        /** true = incoming-request consent screen: primary button reads "Accept". */
        const val EXTRA_ACCEPT = "acceptMode"
    }
}
