package com.michaelp.doable

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.michaelp.doable.auth.AuthRepository
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AuthTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val auth = AuthRepository(context, OkHttpClient())

    @Test
    fun challengeMatchesRfc7636Example() {
        // RFC 7636, appendix B.
        assertEquals(
            "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
            AuthRepository.codeChallenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"),
        )
    }

    @Test
    fun onlyHttpsAddresses() {
        assertEquals("https://home.example.com", auth.normaliseBaseUrl(" home.example.com/ "))
        assertEquals("https://home.example.com:8443", auth.normaliseBaseUrl("https://home.example.com:8443"))
        assertNull(auth.normaliseBaseUrl("http://home.example.com"))
        assertNull(auth.normaliseBaseUrl("HTTP://home.example.com"))
        assertNull(auth.normaliseBaseUrl(""))
    }

    @Test
    fun loginSendsChallengeAndVerifier() = runTest {
        val server = MockWebServer()
        server.enqueue(MockResponse().setBody("""{"access_token":"a","refresh_token":"r","expires_in":1800}"""))
        server.start()
        try {
            val base = server.url("/").toString().trimEnd('/')
            val login = auth.startLogin(base)
            assertEquals("S256", login.getQueryParameter("code_challenge_method"))
            val challenge = login.getQueryParameter("code_challenge")!!
            val state = login.getQueryParameter("state")!!
            // The token call fails at encrypting the refresh token (no Android Keystore under
            // Robolectric); the request it sent is what this test checks.
            runCatching { auth.finishLogin(Uri.parse("doable://auth-callback?code=c&state=$state")) }
            val body = server.takeRequest().body.readUtf8()
            val verifier = Regex("code_verifier=([^&]+)").find(body)!!.groupValues[1]
            assertEquals(challenge, AuthRepository.codeChallenge(verifier))
            assertTrue(verifier.length in 43..128)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun onlyHomeAssistantsOwnRefusalSignsOut() {
        assertTrue(AuthRepository.loginRefused(400, """{"error":"invalid_grant"}"""))
        assertTrue(AuthRepository.loginRefused(403, """{"error":"access_denied","error_description":"User is not active"}"""))
        // A proxy's error page, an IP ban or a geo-block is not a refused login.
        assertEquals(false, AuthRepository.loginRefused(403, "<html><body>403 Forbidden</body></html>"))
        assertEquals(false, AuthRepository.loginRefused(400, "<html>400 Bad Request</html>"))
        assertEquals(false, AuthRepository.loginRefused(403, ""))
        assertEquals(false, AuthRepository.loginRefused(500, """{"error":"invalid_grant"}"""))
    }
}
