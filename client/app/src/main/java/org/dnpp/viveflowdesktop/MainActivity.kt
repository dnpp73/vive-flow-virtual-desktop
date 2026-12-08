package org.dnpp.viveflowdesktop

import android.content.Context
import android.os.Bundle
import android.util.Log
import com.htc.vr.sdk.VRActivity
import org.dnpp.viveflowdesktop.config.SettingsStore
import org.dnpp.viveflowdesktop.config.SharedPreferencesBackend
import org.dnpp.viveflowdesktop.session.DebugBroadcastController
import org.dnpp.viveflowdesktop.session.SessionCoordinator

/**
 * Thin Wave VR entry-point Activity.
 *
 * All streaming, decoding, audio, spatial settings, and VR HUD responsibilities live in
 * `SessionCoordinator` and pure domain modules so this class strictly forwards Android lifecycle.
 */
@KeepForJni
class MainActivity : VRActivity() {
    companion object {
        private const val TAG = "ViveFlowDesktop"
    }

    private var coordinator: SessionCoordinator? = null
    private var broadcastController: DebugBroadcastController? = null

    override fun onCreate(icicle: Bundle?) {
        Log.i(TAG, "=== MainActivity.onCreate ===")
        val prefs = getSharedPreferences(SettingsStore.PREFS_NAME, Context.MODE_PRIVATE)
        val store = SettingsStore(SharedPreferencesBackend(prefs))
        val pkgInfo =
            try {
                packageManager.getPackageInfo(packageName, 0)
            } catch (_: Exception) {
                null
            }
        val versionName = pkgInfo?.versionName ?: "1.0.0"
        val buildCode = pkgInfo?.longVersionCode?.toString() ?: "1"

        val session =
            SessionCoordinator(
                settingsStore = store,
                appVersion = versionName,
                buildNumber = buildCode,
            )
        session.initializeNative()
        coordinator = session

        super.onCreate(icicle)

        val broadcasts = DebugBroadcastController(session)
        broadcasts.register(this)
        broadcastController = broadcasts
    }

    override fun onResume() {
        super.onResume()
        coordinator?.onActivityResume()
    }

    override fun onPause() {
        coordinator?.onActivityPause()
        super.onPause()
    }

    override fun onDestroy() {
        broadcastController?.unregister(this)
        broadcastController = null
        coordinator?.shutdown()
        coordinator = null
        super.onDestroy()
    }
}
