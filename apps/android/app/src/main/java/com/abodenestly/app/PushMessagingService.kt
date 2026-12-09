package com.abodenestly.app

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * PANT-16. A new FCM token goes to `POST /devices` (AC1). A push that arrives while the app is open only starts a sync, which
 * pulls the new inbox row; the system shows pushes that arrive in the background from their `notification` block, and a tap on
 * one reaches [MainActivity] as intent extras (AC2).
 */
class PushMessagingService : FirebaseMessagingService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val graph get() = (application as AbodeNestlyApp).graph

    override fun onNewToken(token: String) {
        scope.launch { graph.push.onNewToken(token) }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        graph.sync.kick()
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }
}
