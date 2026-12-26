package plateit

import android.app.Activity
import android.content.Context
import android.os.Build
import android.view.Window
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

private const val UNLOCK_METHODS = Authenticators.BIOMETRIC_STRONG or
    Authenticators.BIOMETRIC_WEAK or Authenticators.DEVICE_CREDENTIAL

enum class AppLockCapability { Available, NotEnrolled, Unavailable }

fun appLockCapability(context: Context): AppLockCapability =
    when (BiometricManager.from(context).canAuthenticate(UNLOCK_METHODS)) {
        BiometricManager.BIOMETRIC_SUCCESS -> AppLockCapability.Available
        BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> AppLockCapability.NotEnrolled
        else -> AppLockCapability.Unavailable
    }

fun promptAppUnlock(
    activity: FragmentActivity,
    title: String = "Unlock plateit",
    subtitle: String = "Verify your identity to view your diary",
    onSuccess: () -> Unit,
    onError: (String) -> Unit
) {
    val callback = object : BiometricPrompt.AuthenticationCallback() {
        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onSuccess()
        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) = onError(errString.toString())
    }
    val prompt = BiometricPrompt.PromptInfo.Builder()
        .setTitle(title)
        .setSubtitle(subtitle)
        .setAllowedAuthenticators(UNLOCK_METHODS)
        .build()
    BiometricPrompt(activity, ContextCompat.getMainExecutor(activity), callback).authenticate(prompt)
}

fun applyWindowPrivacy(window: Window, secureRecents: Boolean, appLock: Boolean = false) {
    val activity = window.context as? Activity ?: window.callback as? Activity
    val supportsRecents = Build.VERSION.SDK_INT >= 33 && activity != null
    if (Build.VERSION.SDK_INT >= 33) activity?.setRecentsScreenshotEnabled(!secureRecents && !appLock)
    if (appLock || secureRecents && !supportsRecents) window.addFlags(FLAG_SECURE)
    else window.clearFlags(FLAG_SECURE)
}

@Composable fun AppLockScreen(error: String, onUnlock: () -> Unit) {
    Surface(Modifier.fillMaxSize(), color = colors.background) {
        Column(
            Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(Icons.Outlined.Lock, null, Modifier.size(36.dp))
            Heading("plateit is locked")
            if (error.isNotBlank()) Text(error, color = colors.error)
            Action("Unlock", onClick = onUnlock)
        }
    }
}
