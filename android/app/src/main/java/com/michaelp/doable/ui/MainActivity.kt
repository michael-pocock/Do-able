package com.michaelp.doable.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.lifecycleScope
import com.michaelp.doable.DoableApp
import com.michaelp.doable.auth.AuthRepository
import com.michaelp.doable.ui.login.LoginScreen
import com.michaelp.doable.ui.theme.DoableTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val loginError = mutableStateOf<String?>(null)
    private val loginBusy = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as DoableApp
        handleIntent(intent)
        setContent {
            DoableTheme {
                val auth by app.container.auth.state.collectAsState()
                when (auth) {
                    is AuthRepository.AuthState.SignedOut -> LoginScreen(
                        auth = app.container.auth,
                        error = loginError.value,
                        busy = loginBusy.value,
                        onError = { loginError.value = it },
                    )
                    is AuthRepository.AuthState.SignedIn -> DoableNav(app)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    /** The login answer from Home Assistant: doable://auth-callback?code=...&state=... */
    private fun handleIntent(intent: Intent?) {
        val uri = intent?.data ?: return
        if (uri.scheme != "doable" || uri.host != "auth-callback") return
        setIntent(Intent(this, MainActivity::class.java))
        val app = application as DoableApp
        loginBusy.value = true
        lifecycleScope.launch {
            try {
                app.container.auth.finishLogin(uri)
                loginError.value = null
                app.startLive()
            } catch (e: Exception) {
                loginError.value = e.message ?: "Login failed"
            } finally {
                loginBusy.value = false
            }
        }
    }
}
