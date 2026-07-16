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

    private lateinit var container: LinearLayout
    private var profileJson: String? = null
    private var extraMeta: String? = null
    private var profileUpdateId: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_peer_detail)

        profileJson = intent.getStringExtra(EXTRA_PROFILE_JSON)
        extraMeta = intent.getStringExtra(EXTRA_META)
        profileUpdateId = intent.getStringExtra(EXTRA_PROFILE_UPDATE_ID)
        container = findViewById(R.id.peerDetailContainer)
        renderProfile(profileJson, loading = profileUpdateId != null)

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

    override fun onStart() {
        super.onStart()
        profileUpdateId?.let { requestId ->
            val observing = PeerProfileUpdateBus.observe(requestId) { state ->
                runOnUiThread {
                    profileJson = state.profileJson
                    renderProfile(profileJson, state.loading)
                }
            }
            // Process recreation loses the in-memory BLE operation; keep the fallback usable
            // instead of leaving a progress indicator spinning forever.
            if (!observing) renderProfile(profileJson, loading = false)
        }
    }

    override fun onStop() {
        profileUpdateId?.let(PeerProfileUpdateBus::removeObserver)
        super.onStop()
    }

    private fun renderProfile(json: String?, loading: Boolean) {
        val profile = json?.let { runCatching { UserProfile.fromJson(it) }.getOrNull() }
        container.removeAllViews()
        container.addView(
            ProfileCard.build(
                this,
                profile,
                extraMeta,
                loadProgress = if (loading) -1 else 100,
            ),
        )
    }

    override fun onDestroy() {
        if (!isChangingConfigurations) profileUpdateId?.let(PeerProfileUpdateBus::clear)
        ProfileCard.cleanupCache(this)
        super.onDestroy()
    }

    companion object {
        const val EXTRA_PROFILE_JSON = "profileJson"
        const val EXTRA_META = "meta"

        /** true = incoming-request consent screen: primary button reads "Accept". */
        const val EXTRA_ACCEPT = "acceptMode"

        /** Process-local [PeerProfileUpdateBus] key for an in-flight BLE preview read. */
        const val EXTRA_PROFILE_UPDATE_ID = "profileUpdateId"
    }
}
