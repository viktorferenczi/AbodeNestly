package com.abodenestly.app

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * PANT-16: starts Firebase from the `FCM_*` BuildConfig values instead of a `google-services.json`, so a clone builds and runs
 * without a Firebase project. With any value empty [start] does nothing and every push call answers "no token", which the
 * registrar treats as nothing to register.
 */
object FirebaseSetup {
    /** True when this build carries Firebase keys. */
    val configured: Boolean
        get() = listOf(BuildConfig.FCM_API_KEY, BuildConfig.FCM_APP_ID, BuildConfig.FCM_PROJECT_ID, BuildConfig.FCM_SENDER_ID).all { it.isNotBlank() }

    /** Initialises the default [FirebaseApp] once; false when push is not configured. */
    fun start(context: Context): Boolean {
        if (!configured) return false
        if (FirebaseApp.getApps(context).isEmpty()) {
            FirebaseApp.initializeApp(
                context,
                FirebaseOptions.Builder()
                    .setApiKey(BuildConfig.FCM_API_KEY)
                    .setApplicationId(BuildConfig.FCM_APP_ID)
                    .setProjectId(BuildConfig.FCM_PROJECT_ID)
                    .setGcmSenderId(BuildConfig.FCM_SENDER_ID)
                    .build(),
            )
        }
        return true
    }

    /** The current FCM token, or null when push is off or Firebase could not issue one (offline, no Play services). */
    suspend fun token(context: Context): String? {
        if (!start(context)) return null
        return suspendCancellableCoroutine { continuation ->
            FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
                if (continuation.isActive) continuation.resume(if (task.isSuccessful) task.result else null)
            }
        }
    }
}
