package com.basilyok.looprec.sync

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.basilyok.looprec.LoopRecApplication
import com.basilyok.looprec.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Handles the `com.basilyok.looprec:/oauth2redirect` callback for the optional custom Google
 * OAuth PKCE flow and immediately returns to [MainActivity].
 */
class OAuthRedirectActivity : Activity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val data = intent?.data
        val app = application as LoopRecApplication
        if (data != null) {
            scope.launch {
                app.googleDriveAuthManager.completePkceAuth(data)
                navigateBack()
            }
        } else {
            navigateBack()
        }
    }

    private fun navigateBack() {
        val back = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        startActivity(back)
        finish()
    }
}
