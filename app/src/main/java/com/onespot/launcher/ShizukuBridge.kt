package com.onespot.launcher

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.provider.Settings
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku

object ShizukuBridge {
    private val lock = Any()
    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile private var shellService: IShizukuShellService? = null
    @Volatile private var isBound = false
    @Volatile private var pendingService: CompletableDeferred<IShizukuShellService?>? = null
    @Volatile private var persistentGrantsAttempted = false

    private val userServiceArgs by lazy {
        Shizuku.UserServiceArgs(
            ComponentName(BuildConfig.APPLICATION_ID, ShizukuShellService::class.java.name)
        )
            .daemon(true)
            .processNameSuffix("shell")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val iface = IShizukuShellService.Stub.asInterface(service)
            synchronized(lock) {
                shellService = iface
                isBound = iface != null
                pendingService?.complete(iface)
                pendingService = null
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            synchronized(lock) {
                shellService = null
                isBound = false
                pendingService?.complete(null)
                pendingService = null
            }
        }
    }

    fun isShizukuReady(): Boolean {
        return try {
            Shizuku.pingBinder() &&
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (_: Throwable) {
            false
        }
    }

    fun ensureBound(): Boolean {
        if (!isShizukuReady()) return false
        synchronized(lock) {
            if (shellService != null) {
                grantPersistentPermissionsOnce()
                return true
            }
            if (pendingService == null) {
                pendingService = CompletableDeferred()
            }
            if (!isBound) {
                return try {
                    Shizuku.bindUserService(userServiceArgs, connection)
                    grantPersistentPermissionsOnce()
                    true
                } catch (_: Throwable) {
                    pendingService?.complete(null)
                    pendingService = null
                    false
                }
            }
            return true
        }
    }

    private fun grantPersistentPermissionsOnce() {
        if (persistentGrantsAttempted) return
        persistentGrantsAttempted = true
        bgScope.launch {
            val pkg = BuildConfig.APPLICATION_ID
            exec("pm", "grant", pkg, Manifest.permission.CALL_PHONE)
            exec("pm", "grant", pkg, Manifest.permission.WRITE_SECURE_SETTINGS)
            exec("appops", "set", pkg, "WRITE_SETTINGS", "allow")
        }
    }

    private suspend fun awaitService(): IShizukuShellService? {
        shellService?.let { return it }
        val deferred = withContext(Dispatchers.Main) {
            if (!ensureBound()) return@withContext null
            synchronized(lock) { pendingService }
        } ?: return shellService
        return withTimeoutOrNull(2000L) { deferred.await() } ?: shellService
    }

    suspend fun exec(vararg args: String): String = withContext(Dispatchers.IO) {
        repeat(2) { attempt ->
            val svc = awaitService() ?: return@withContext "Shizuku not connected"
            try {
                return@withContext svc.runCommand(arrayOf(*args))
            } catch (e: Exception) {
                synchronized(lock) {
                    shellService = null
                    isBound = false
                }
                if (attempt == 1) {
                    return@withContext "ERR: ${e.message}"
                }
            }
        }
        "Shizuku not connected"
    }

    // --- One UI Exclusive Power Actions ---

    suspend fun placeDirectCall(rawNumber: String): String {
        val sanitized = rawNumber.replace(Regex("[^0-9+*#-]"), "")
        if (sanitized.isBlank()) return "ERR: Invalid number"
        return exec("am", "start", "-a", "android.intent.action.CALL", "-d", "tel:$sanitized")
    }

    suspend fun setRefreshRate(context: Context, adaptive120Hz: Boolean): String {
        if (isShizukuReady()) {
            return exec("settings", "put", "secure", "refresh_rate_mode", if (adaptive120Hz) "1" else "0")
        }
        return writeSecureInt(context, "refresh_rate_mode", if (adaptive120Hz) 1 else 0)
    }

    suspend fun setExtraDim(context: Context, enabled: Boolean): String {
        if (isShizukuReady()) {
            return exec("settings", "put", "secure", "reduce_bright_colors_activated", if (enabled) "1" else "0")
        }
        return writeSecureInt(context, "reduce_bright_colors_activated", if (enabled) 1 else 0)
    }

    suspend fun setEyeComfort(context: Context, enabled: Boolean): String {
        if (isShizukuReady()) {
            return exec("settings", "put", "system", "blue_light_filter", if (enabled) "1" else "0")
        }
        return writeSystemInt(context, "blue_light_filter", if (enabled) 1 else 0)
    }

    suspend fun setDarkMode(enabled: Boolean): String =
        exec("cmd", "uimode", "night", if (enabled) "yes" else "no")

    suspend fun setPowerSaving(context: Context, enabled: Boolean): String {
        if (isShizukuReady()) {
            return exec("settings", "put", "global", "low_power", if (enabled) "1" else "0")
        }
        return writeGlobalInt(context, "low_power", if (enabled) 1 else 0)
    }

    suspend fun toggleWifi(enabled: Boolean): String =
        exec("svc", "wifi", if (enabled) "enable" else "disable")

    suspend fun toggleBluetooth(enabled: Boolean): String =
        exec("cmd", "bluetooth_manager", if (enabled) "enable" else "disable")

    suspend fun setAutoRotate(context: Context, enabled: Boolean): String {
        if (isShizukuReady()) {
            return exec("settings", "put", "system", "accelerometer_rotation", if (enabled) "1" else "0")
        }
        return writeSystemInt(context, Settings.System.ACCELEROMETER_ROTATION, if (enabled) 1 else 0)
    }

    suspend fun setDnd(enabled: Boolean): String =
        exec("cmd", "notification", "set_dnd", if (enabled) "on" else "off")

    suspend fun forceStopApp(packageName: String): String =
        exec("am", "force-stop", packageName)

    private fun hasSecureSettings(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_SECURE_SETTINGS) ==
            PackageManager.PERMISSION_GRANTED

    private fun writeSecureInt(context: Context, key: String, value: Int): String {
        if (!hasSecureSettings(context)) return "Shizuku not connected"
        return try {
            Settings.Secure.putInt(context.contentResolver, key, value)
            ""
        } catch (e: Exception) {
            "ERR: ${e.message}"
        }
    }

    private fun writeGlobalInt(context: Context, key: String, value: Int): String {
        if (!hasSecureSettings(context)) return "Shizuku not connected"
        return try {
            Settings.Global.putInt(context.contentResolver, key, value)
            ""
        } catch (e: Exception) {
            "ERR: ${e.message}"
        }
    }

    private fun writeSystemInt(context: Context, key: String, value: Int): String {
        if (!Settings.System.canWrite(context)) return "Shizuku not connected"
        return try {
            Settings.System.putInt(context.contentResolver, key, value)
            ""
        } catch (e: Exception) {
            "ERR: ${e.message}"
        }
    }
}
