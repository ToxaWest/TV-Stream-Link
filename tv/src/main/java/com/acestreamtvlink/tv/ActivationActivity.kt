package com.acestreamtvlink.tv

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle

/** Starts the hidden receiver once after sideloading, then immediately disappears. */
class ActivationActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val service = Intent(this, ReceiverService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(service) else startService(service)
        finish()
    }
}
