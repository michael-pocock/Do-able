package com.michaelp.doable.ui.login

import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.michaelp.doable.auth.AuthRepository

@Composable
fun LoginScreen(auth: AuthRepository, error: String?, busy: Boolean, onError: (String?) -> Unit) {
    val context = LocalContext.current
    var address by rememberSaveable { mutableStateOf("") }

    fun signIn() {
        val base = auth.normaliseBaseUrl(address)
        if (base == null) {
            onError("Enter your Home Assistant https address, for example https://home.example.com")
            return
        }
        onError(null)
        CustomTabsIntent.Builder().build().launchUrl(context, auth.startLogin(base))
    }

    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.safeDrawingPadding().padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("Do-able", style = MaterialTheme.typography.headlineLarge)
            Text(
                "Sign in with your Home Assistant account. Your lists are stored on your Home Assistant server.",
                style = MaterialTheme.typography.bodyLarge,
            )
            OutlinedTextField(
                value = address,
                onValueChange = { address = it },
                label = { Text("Home Assistant address") },
                placeholder = { Text("https://home.example.com") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { signIn() }),
                modifier = Modifier.fillMaxWidth(),
            )
            if (error != null) Text(error, color = MaterialTheme.colorScheme.error)
            if (busy) CircularProgressIndicator() else Button(onClick = ::signIn) { Text("Sign in") }
        }
    }
}
