package eu.kanade.tachiyomi.ui.deeplink

import android.app.Activity
import android.app.SearchManager
import android.content.Intent
import android.os.Bundle
import eu.kanade.tachiyomi.ui.main.MainActivity

class DeepLinkActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val target = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
        }
        when (val action = intent.action) {
            Intent.ACTION_APPLICATION_PREFERENCES -> target.action = action
            Intent.ACTION_SEARCH, Intent.ACTION_SEND, "com.google.android.gms.actions.SEARCH_ACTION",
            MainActivity.INTENT_SEARCH,
            -> {
                val query = intent.getStringExtra(SearchManager.QUERY)
                    ?: intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
                if (!query.isNullOrBlank()) {
                    target.action = action
                    target.putExtra(SearchManager.QUERY, query)
                    if (action == MainActivity.INTENT_SEARCH) {
                        target.putExtra(
                            MainActivity.INTENT_SEARCH_FILTER,
                            intent.getStringExtra(MainActivity.INTENT_SEARCH_FILTER),
                        )
                    }
                }
            }
        }
        if (target.action != null) startActivity(target)
        finish()
    }
}
