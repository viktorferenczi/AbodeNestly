package com.abodenestly.app

import android.content.Context
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.abodenestly.core.api.ApiService
import com.abodenestly.core.api.HttpApiService
import com.abodenestly.core.auth.AuthService
import com.abodenestly.core.auth.DataStoreLastHouseholdStore
import com.abodenestly.core.auth.DataStoreProfileCache
import com.abodenestly.core.auth.LastHouseholdStore
import com.abodenestly.core.members.DataStoreMembersCache
import com.abodenestly.core.push.PushRegistrar
import com.abodenestly.core.push.PushRouter
import androidx.core.app.NotificationManagerCompat
import com.abodenestly.core.profile.DataStoreProfileOutbox
import com.abodenestly.core.attachments.AttachmentLoader
import com.abodenestly.core.attachments.HttpAttachmentLoader
import com.abodenestly.core.profile.HttpAvatarLoader
import com.abodenestly.core.profile.HttpProfileRemote
import com.abodenestly.core.profile.ProfileDeps
import com.abodenestly.core.profile.ProfileOutbox
import com.abodenestly.core.profile.ProfileSync
import com.abodenestly.core.members.MembersCache
import com.abodenestly.core.auth.ProfileCache
import com.abodenestly.core.auth.SessionViewModel
import com.abodenestly.core.auth.SupabaseAuthService
import com.abodenestly.sync.RealtimeSubscribing
import com.abodenestly.core.settings.DataStoreHouseholdCache
import com.abodenestly.core.settings.HouseholdCache
import com.abodenestly.core.switcher.DataStoreHouseholdsCache
import com.abodenestly.core.switcher.HouseholdsCache
import com.abodenestly.core.search.DataStoreRecentSearchStore
import com.abodenestly.core.search.RecentSearchStore
import com.abodenestly.sync.DatabaseRegistry
import com.abodenestly.sync.BackgroundSyncScheduler
import com.abodenestly.sync.LiveSyncEngine
import com.abodenestly.sync.SyncEngine
import com.abodenestly.sync.SyncScheduler
import com.abodenestly.sync.hasPushablePending
import com.abodenestly.core.signin.SignInViewModel
import com.abodenestly.core.welcome.WelcomeViewModel
import com.abodenestly.core.welcome.land
import com.abodenestly.shared.AppConfig
import com.abodenestly.ui.NetworkMonitor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import java.io.File

/** Hand-written DI container (no Hilt, SKILL "Architecture"): created once in [AbodeNestlyApp]. */
class AppGraph(context: Context) {
    val config = AppConfig(
        apiBaseUrl = BuildConfig.API_BASE_URL,
        webBaseUrl = BuildConfig.WEB_BASE_URL,
        supabaseUrl = BuildConfig.SUPABASE_URL,
        supabaseAnonKey = BuildConfig.SUPABASE_ANON_KEY,
        authScheme = BuildConfig.AUTH_URL_SCHEME,
    )
    private val supabaseAuth = SupabaseAuthService(config)
    val auth: AuthService = supabaseAuth
    /** SHOP-09: household changes from Supabase Realtime, on the client Auth already built. `AppRoot` keeps the subscription. */
    val realtime: RealtimeSubscribing = supabaseAuth.realtimeService()
    private val http = HttpApiService(config, auth)
    val api: ApiService = http
    /** PANT-10: loads stored item photos with the signed-in session. */
    val attachmentLoader: AttachmentLoader = HttpAttachmentLoader(config, auth)
    val network: NetworkMonitor = NetworkMonitor.observing(context)
    val lastHousehold: LastHouseholdStore =
        DataStoreLastHouseholdStore.create(context, CoroutineScope(SupervisorJob() + Dispatchers.IO))
    val membersCache: MembersCache =
        DataStoreMembersCache.create(context, CoroutineScope(SupervisorJob() + Dispatchers.IO))
    /** Every household of the signed-in person, for the switcher (CORE-07). Settings writes follow into it. */
    val householdsCache: HouseholdsCache =
        DataStoreHouseholdsCache.create(context, CoroutineScope(SupervisorJob() + Dispatchers.IO))
    val householdCache: HouseholdCache =
        DataStoreHouseholdCache.create(context, CoroutineScope(SupervisorJob() + Dispatchers.IO), householdsCache)
    /** One Room database per household (SPEC §6.1); the session opens the current one. */
    val database = DatabaseRegistry(context)
    /** Recent searches per household (CORE-09). */
    val recentSearches: RecentSearchStore =
        DataStoreRecentSearchStore.create(context, CoroutineScope(SupervisorJob() + Dispatchers.IO))
    val profileCache: ProfileCache =
        DataStoreProfileCache.create(context, CoroutineScope(SupervisorJob() + Dispatchers.IO))
    val profileOutbox: ProfileOutbox =
        DataStoreProfileOutbox.create(context, CoroutineScope(SupervisorJob() + Dispatchers.IO))

    /** Lives as long as the process; the drain triggers below are collected on it. */
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val profileSync = ProfileSync(
        profileOutbox, HttpProfileRemote(config, auth), profileCache,
        currentUser = { auth.currentSession()?.userId }, scope = appScope,
    )
    /** SHOP-08: push the outbox, then pull, for the open household (SPEC §6.4). SHOP-09: a Realtime event kicks it too. */
    val sync: SyncEngine = LiveSyncEngine(http, database, isOnline = { network.isOnline.value }, scope = appScope)
    private val background: BackgroundSyncScheduler = SyncScheduler(context)
    val profileDeps = ProfileDeps(
        profileCache, profileOutbox, profileSync, HttpAvatarLoader(config, auth), avatarDir = File(context.filesDir, "avatars"),
    )

    /** PANT-16: registers the FCM token with `POST /devices` when notifications are allowed (AC1). */
    val push = PushRegistrar(
        api = http, token = { FirebaseSetup.token(context.applicationContext) },
        allowed = { NotificationManagerCompat.from(context).areNotificationsEnabled() },
    )

    /** PANT-16 AC2: the item a tapped eat-soon notice names, from the launch intent or the inbox to the Pantry tab. */
    val pushRouter = PushRouter()

    private val mutableForeground = MutableStateFlow(false)

    /** True between the process's START and STOP; Realtime is dropped while it is false (SHOP-09). */
    val foreground: StateFlow<Boolean> = mutableForeground.asStateFlow()

    init {
        // Triggers (CORE-06): connectivity returning, and a session appearing (a queue left by an earlier run).
        appScope.launch { network.isOnline.filter { it }.collect { profileSync.kick() } }
        appScope.launch { auth.sessionChanges.filter { it != null }.collect { profileSync.kick() } }
        // CORE-08: the same connectivity trigger, plus entering or switching a household (its database just opened).
        appScope.launch { network.isOnline.filter { it }.collect { sync.kick() } }
        appScope.launch { database.current.filter { it != null }.collect { sync.kick() } }
        // PANT-16 AC1: a signed-in start registers the device token when the person already allowed notifications.
        appScope.launch { auth.sessionChanges.filter { it != null }.collect { push.start() } }
        // SHOP-08: every 5 minutes while foregrounded, and one background pass when leaving with writes still queued.
        background.schedulePeriodic()
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            private var ticker: Job? = null

            override fun onStart(owner: LifecycleOwner) {
                mutableForeground.value = true
                sync.kick()
                ticker = appScope.launch { while (true) { delay(FOREGROUND_TICK_MS); sync.kick() } }
            }

            override fun onStop(owner: LifecycleOwner) {
                mutableForeground.value = false
                ticker?.cancel()
                ticker = null
                appScope.launch {
                    val household = database.current.value ?: return@launch
                    if (database.hasPushablePending(household)) background.scheduleOnce()
                }
            }
        })
    }

    private companion object {
        const val FOREGROUND_TICK_MS = 5 * 60 * 1000L
    }

    val viewModelFactory = object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = when (modelClass) {
            SessionViewModel::class.java -> SessionViewModel(auth, lastHousehold, isOnline = { network.isOnline.value }, profileCache = profileCache, profileOutbox = profileOutbox, database = database, householdsCache = householdsCache, api = api)
            SignInViewModel::class.java -> SignInViewModel(auth, redirectTo = config.authCallbackUrl)
            else -> error("Unknown view model ${modelClass.name}")
        } as T
    }

    /** Welcome hands its outcome to the session, so it is built with the session view model. */
    fun welcomeFactory(session: SessionViewModel) = object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            WelcomeViewModel(api, onLanded = session::land) as T
    }
}
