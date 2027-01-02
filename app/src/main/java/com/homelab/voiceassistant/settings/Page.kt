package com.homelab.voiceassistant.settings

import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.widget.FrameLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import com.homelab.voiceassistant.R

/** One page of the settings, with its title and a way back. */
abstract class Page(private val content: Int, private val pageTitle: Int) : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.page)
        matchSystemBars()
        layoutInflater.inflate(content, findViewById<FrameLayout>(R.id.pageContent))
        findViewById<androidx.appcompat.widget.Toolbar>(R.id.toolbar).apply {
            setTitle(pageTitle)
            setNavigationOnClickListener { onBackPressedDispatcher.onBackPressed() }
        }
        setTitle(pageTitle) // what TalkBack announces
    }
}

/** Android ignores the theme's setting for the buttons at the bottom. */
internal fun AppCompatActivity.matchSystemBars() {
    val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightNavigationBars = !night
}

internal fun AppCompatActivity.toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
internal fun AppCompatActivity.toast(text: Int) = toast(getString(text))

internal inline fun <reified T : AppCompatActivity> AppCompatActivity.open() = startActivity(Intent(this, T::class.java))

internal fun AppCompatActivity.openWeb(address: String) {
    runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(address))) }.onFailure { toast(address) }
}
