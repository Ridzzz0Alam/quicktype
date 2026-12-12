package com.example.quicktype

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast

/**
 * "Save to QuickType" in the share menu: share a sticker, GIF or image from any app
 * (gallery, browser, chat apps that allow sharing) and it is added to the keyboard.
 */
class StickerImportActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uris = sharedUris(intent)
        if (uris.isEmpty()) {
            Toast.makeText(this, "Nothing to save", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        Thread {
            val (saved, dupes) = StickerStore.importAll(this, uris)
            runOnUiThread {
                val msg = when {
                    saved == 0 && dupes > 0 -> "Already in QuickType stickers"
                    saved == 0 -> "Couldn't save - only GIF, PNG, WebP and JPEG images work"
                    saved == 1 -> "Saved to QuickType stickers"
                    else -> "Saved $saved to QuickType stickers"
                }
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                finish() // read access to the shared files ends with this screen, so finish last
            }
        }.start()
    }

    @Suppress("DEPRECATION")
    private fun sharedUris(intent: Intent): List<Uri> = when (intent.action) {
        Intent.ACTION_SEND -> listOfNotNull(intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri)
        Intent.ACTION_SEND_MULTIPLE ->
            intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
        else -> emptyList()
    }
}
