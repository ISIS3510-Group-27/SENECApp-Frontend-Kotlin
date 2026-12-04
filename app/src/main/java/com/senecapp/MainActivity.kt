package com.senecapp

import android.app.Application
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import com.senecapp.auth.SessionRepository
import com.senecapp.data.ProfileRepository
import com.senecapp.data.SavedSessionProfile
import com.senecapp.data.UserProfile
import com.senecapp.data.isOnline
import com.senecapp.data.networkStatus
import com.senecapp.sensors.AdaptiveContrastPolicy
import com.senecapp.ui.*
import androidx.activity.compose.setContent

class MainActivity : ComponentActivity(), SensorEventListener {
    private val sessionViewModel by lazy {
        ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                SessionViewModel(SessionRepository(application), ProfileRepository(),
                    SavedSessionProfile(application.noBackupFilesDir.resolve("session-profile.json")),
                    isOnline = { isOnline(application) }) as T
        })[SessionViewModel::class.java]
    }
    private val registrationViewModel by lazy { ViewModelProvider(this)[RegistrationViewModel::class.java] }
    private val sensorManager by lazy { getSystemService(Context.SENSOR_SERVICE) as SensorManager }
    private val lightSensor by lazy { sensorManager.getDefaultSensor(Sensor.TYPE_LIGHT) }
    private val contrastPolicy = AdaptiveContrastPolicy()
    private val highContrast = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            AuthTheme {
                val session = sessionViewModel.state
                var registering by rememberSaveable { mutableStateOf(false) }
                LaunchedEffect(session.phase, session.uid) {
                    if (session.phase == SessionPhase.SIGNED_OUT) {
                        registering = false
                        registrationViewModel.clear()
                    } else {
                        registering = false
                        if (session.phase == SessionPhase.VERIFICATION) registrationViewModel.restoreAccount()
                    }
                }
                LaunchedEffect(registrationViewModel.state.verified, session.phase) {
                    if (session.phase == SessionPhase.VERIFICATION && registrationViewModel.state.verified) {
                        sessionViewModel.checkSession()
                    }
                }
                fun leaveRegistration() {
                    registrationViewModel.useAnotherAccount()
                    sessionViewModel.signOut()
                    registering = false
                }
                BackHandler(enabled = (registering && session.phase == SessionPhase.SIGNED_OUT) || session.phase == SessionPhase.VERIFICATION) {
                    if (!registrationViewModel.state.busy) leaveRegistration()
                }
                when (session.phase) {
                    SessionPhase.SIGNED_OUT, SessionPhase.VERIFICATION -> {
                        if (registering || session.phase == SessionPhase.VERIFICATION) {
                            RegistrationScreen(registrationViewModel.state, registrationViewModel::create,
                                registrationViewModel::resend, registrationViewModel::checkVerification,
                                onAnotherAccount = ::leaveRegistration, onClose = ::leaveRegistration)
                        } else SignInScreen(session, sessionViewModel::signIn, sessionViewModel::resetPassword,
                            onCreateAccount = { registrationViewModel.clear(); registering = true },
                            onClearMessage = sessionViewModel::clearMessage,
                            onMicrosoft = { sessionViewModel.signInMicrosoft(this@MainActivity) })
                    }
                    SessionPhase.CHECKING -> SessionStatus("Checking your session")
                    SessionPhase.SESSION_ERROR -> SessionStatus("Check your session", session.error,
                        onRetry = sessionViewModel::checkSession, onSignOut = { sessionViewModel.signOut() })
                    else -> LocalBackendAccess(onSignOut = { sessionViewModel.signOut() }) {
                        when (session.phase) {
                            SessionPhase.PROFILE_LOADING -> {
                                LaunchedEffect(session.uid) { sessionViewModel.loadProfile() }
                                SessionStatus("Loading your profile", onSignOut = { sessionViewModel.signOut() })
                            }
                            SessionPhase.PROFILE_ERROR -> SessionStatus("Could not load your profile", session.error,
                                onRetry = sessionViewModel::loadProfile, onSignOut = { sessionViewModel.signOut() })
                            SessionPhase.SIGNED_IN -> key(session.uid) {
                                if (session.usingSavedProfile) {
                                    LaunchedEffect(session.uid) {
                                        networkStatus(application).collect { online ->
                                            if (online) sessionViewModel.loadProfile()
                                        }
                                    }
                                }
                                ProtectedContent(requireNotNull(session.uid), requireNotNull(session.profile),
                                    highContrast.value, session.busy, session.error, session.usingSavedProfile,
                                    sessionViewModel::loadProfile, onSignOut = { sessionViewModel.signOut() })
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Camera, gallery and QR scanning return here. Keep the current screen and form intact.
        if (sessionViewModel.state.phase in setOf(SessionPhase.VERIFICATION,
                SessionPhase.PROFILE_ERROR, SessionPhase.SESSION_ERROR) && !registrationViewModel.state.busy) {
            sessionViewModel.checkSession()
        }
        val registered = lightSensor?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL)
        } == true
        if (!registered) { contrastPolicy.reset(); highContrast.value = false }
    }

    override fun onPause() { sensorManager.unregisterListener(this); super.onPause() }
    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_LIGHT || event.values.isEmpty()) return
        val lux = event.values[0]
        if (lux.isFinite() && lux >= 0f) highContrast.value = contrastPolicy.update(lux)
    }
    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}

@Composable
private fun SessionStatus(title: String, error: String? = null, onRetry: (() -> Unit)? = null,
                          onSignOut: (() -> Unit)? = null) {
    DemoView(title, showSampleLabel = false) {
        if (error == null) CircularProgressIndicator(color = viewAccent)
        else ViewText(error)
        onRetry?.let { TextButton(onClick = it) { Text("Retry") } }
        onSignOut?.let { TextButton(onClick = it) { Text("Sign out") } }
    }
}

@Composable
private fun ProtectedContent(uid: String, profile: UserProfile, highContrast: Boolean, profileLoading: Boolean,
                             profileError: String?, usingSavedProfile: Boolean,
                             onRefreshProfile: () -> Unit, onSignOut: () -> Unit) {
    val application = LocalContext.current.applicationContext as Application
    // Requests and account-specific screen state are cleared when this signed-in session closes.
    val owner = remember(uid) { object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() } }
    DisposableEffect(owner) { onDispose { owner.viewModelStore.clear() } }
    val provider = remember(owner) {
        val defaultFactory = ViewModelProvider.AndroidViewModelFactory(application)
        ViewModelProvider(owner, object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                // This ViewModel uses app storage but inherits from a plain ViewModel.
                if (modelClass == ProfileRecommendationsViewModel::class.java) {
                    return requireNotNull(modelClass.cast(ProfileRecommendationsViewModel(application)))
                }
                return defaultFactory.create(modelClass)
            }
        })
    }
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars)) {
        if (usingSavedProfile) {
            Box(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                InfoNotice("Using your saved session. Reconnect to verify it.")
            }
        }
        Box(Modifier.weight(1f)) {
            CampusHomeScreen(uid, profile, highContrast, profileLoading, profileError, onRefreshProfile, onSignOut, provider)
        }
    }
}
