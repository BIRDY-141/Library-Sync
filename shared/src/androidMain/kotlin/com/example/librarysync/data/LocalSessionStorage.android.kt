package com.example.librarysync.data

import android.content.Context
import android.webkit.CookieManager

object AndroidAppContext {
    @Volatile
    var context: Context? = null
        private set

    fun init(appContext: Context) {
        context = appContext.applicationContext
    }
}

private class AndroidSessionStorage(
    private val context: Context?,
) : SessionStorage {

    private val prefs by lazy {
        context?.getSharedPreferences("library_sync_state", Context.MODE_PRIVATE)
    }

    override fun load(): PersistedAppState {
        val raw = prefs?.getString(KEY_STATE, null) ?: return PersistedAppState()
        return runCatching {
            steamJson.decodeFromString(PersistedAppState.serializer(), raw)
        }.getOrDefault(PersistedAppState())
    }

    override fun save(state: PersistedAppState) {
        val encoded = steamJson.encodeToString(PersistedAppState.serializer(), state)
        prefs?.edit()?.putString(KEY_STATE, encoded)?.apply()
    }

    override fun clearSteamCookies() {
        runCatching {
            val cookieManager = CookieManager.getInstance()
            cookieManager.removeAllCookies(null)
            cookieManager.flush()
        }
    }

    companion object {
        private const val KEY_STATE = "persisted_app_state_v1"
    }
}

actual fun createPlatformSessionStorage(): SessionStorage =
    AndroidSessionStorage(AndroidAppContext.context)
