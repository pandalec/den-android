package de.pandale.den.android

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import de.pandale.den.android.ui.ReconnectRequest
import de.pandale.den.android.ui.ReconnectStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ReconnectLaunchController(
    private val activity: ComponentActivity,
    private val store: ReconnectStore,
    private val onRestore: (ReconnectRequest) -> Unit,
    private val onDenied: () -> Unit,
    private val onInvalid: () -> Unit,
) {
    private var waiting = false
    private var pendingAction: (() -> Unit)? = null
    private var interactionVersion = 0L

    private val permissionLauncher = activity.registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        waiting = false
        val action = pendingAction
        pendingAction = null
        if (granted) {
            action?.invoke()
        } else {
            onDenied()
        }
    }

    fun onCreate() {
        val version = interactionVersion
        activity.lifecycleScope.launch {
            val result = try {
                withContext(Dispatchers.IO) {
                    val present = store.hasSavedRequest()
                    present to if (present) store.load() else null
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (version == interactionVersion) {
                    onInvalid()
                }
                return@launch
            }
            if (version != interactionVersion) {
                return@launch
            }
            val (present, request) = result
            if (!present) {
                return@launch
            }
            if (request == null) {
                onInvalid()
                return@launch
            }
            if (!request.restoreOnLaunch) {
                return@launch
            }
            restore(request)
        }
    }

    fun connect(onConnect: () -> Unit) {
        interactionVersion += 1
        if (waiting) {
            return
        }
        withLocalNetworkPermission(onConnect)
    }

    private fun restore(request: ReconnectRequest) {
        if (waiting) {
            return
        }
        withLocalNetworkPermission { onRestore(request) }
    }

    private fun withLocalNetworkPermission(action: () -> Unit) {
        if (Build.VERSION.SDK_INT >= 37 &&
            ContextCompat.checkSelfPermission(
                activity,
                Manifest.permission.ACCESS_LOCAL_NETWORK,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingAction = action
            waiting = true
            permissionLauncher.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
        } else {
            action()
        }
    }
}
