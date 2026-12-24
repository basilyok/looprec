package com.basilyok.looprec.sync

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.basilyok.looprec.MainActivity

/**
 * Returns the user smoothly from the system browser back to [MainActivity] after the
 * loopback `http://127.0.0.1:<port>` OAuth callback completes.
 */
class OAuthRedirectActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val back = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        startActivity(back)
        finish()
    }
}
