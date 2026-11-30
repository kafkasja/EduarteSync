package dev.eduartesync.auth

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.core.view.WindowCompat
import android.os.Bundle
import android.widget.CheckBox
import android.widget.LinearLayout
import android.view.KeyEvent
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import dev.eduartesync.Config
import dev.eduartesync.R
import dev.eduartesync.settings.AppLocale
import dev.eduartesync.sync.SyncScheduler

/**
 * Shows the normal Eduarte -> school Microsoft login in a WebView. Once the portal loads,
 * the session cookies are saved (on this phone only) and the first sync starts.
 * When the user chose to save their login, the email and password are filled in for them.
 */
class LoginActivity : Activity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocale.localize(newBase))
    }
    private lateinit var webView: WebView
    private var done = false
    private var fillLogin = false
    // The saved password is filled in once per login screen, so a wrong one isn't tried over and over.
    private var passwordFilled = false
    // What was typed on this screen, kept in memory only, for when "Remember" is ticked afterwards.
    private var typedEmail: String? = null
    private var typedPassword: String? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        fillLogin = SavedLogin.isEnabled(this)
        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                    MicrosoftLogin.describeSamlRequest(url)?.let { LoginLog.add(this@LoginActivity, "login: $it") }
                }

                override fun onPageFinished(view: WebView, url: String?) {
                    if (MicrosoftLogin.isMicrosoftPage(url)) LoginLog.page(this@LoginActivity, url)
                    if (!done && SessionManager.isPortalPage(url)) onLoggedIn()
                    if (MicrosoftLogin.isMicrosoftPage(url)) {
                        // Always "stay signed in", otherwise the login expires after a short while.
                        view.evaluateJavascript(MicrosoftLogin.script(pickAccount = fillLogin), null)
                        // Always listens to what is typed, so ticking "Remember" later still works.
                        view.evaluateJavascript(fillScript(), null)
                    }
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                    val text = message.message()
                    if (!text.startsWith(LoginLog.CONSOLE_PREFIX)) return false
                    LoginLog.add(this@LoginActivity, text.removePrefix(LoginLog.CONSOLE_PREFIX))
                    return true
                }
            }
        }
        webView.addJavascriptInterface(SavedLoginBridge(), MicrosoftLogin.BRIDGE)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            addView(rememberBox())
            addView(webView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        })
        // The Microsoft page is light: dark status bar icons, or the clock is unreadable.
        val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = !night
        LoginLog.add(this, "login screen opened")
        webView.loadUrl(Config.PORTAL_URL)
    }

    /**
     * "Remember my email and password", right on the login screen, so it can be turned on
     * before the first login. Same setting as in settings, see [SavedLogin].
     */
    private fun rememberBox() = CheckBox(this).apply {
        text = getString(R.string.login_remember)
        isChecked = fillLogin
        val dp = resources.displayMetrics.density
        // The box has its own inset of about 4dp, which makes the usual 16dp side margin.
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { marginStart = (12 * dp).toInt(); marginEnd = (12 * dp).toInt() }
        setPadding((8 * dp).toInt(), (4 * dp).toInt(), 0, (4 * dp).toInt())
        setOnCheckedChangeListener { _, on ->
            SavedLogin.setEnabled(this@LoginActivity, on)
            // Ticked after typing: save what was typed on this screen so far.
            if (on) {
                typedEmail?.let { SavedLogin.saveEmail(this@LoginActivity, it) }
                typedPassword?.let { SavedLogin.savePassword(this@LoginActivity, it) }
            }
        }
    }

    private fun fillScript() = MicrosoftLogin.fillScript(
        email = SavedLogin.email(this),
        // Not after Microsoft rejected it: the user types the right one here.
        password = if (passwordFilled) null else SavedLogin.passwordToFill(this),
    )

    /** Called from [MicrosoftLogin.fillScript]. */
    private inner class SavedLoginBridge {
        @JavascriptInterface
        fun saveEmail(email: String) = onMicrosoftPage {
            typedEmail = email
            SavedLogin.saveEmail(this@LoginActivity, email) // ignored while "Remember" is off
        }

        @JavascriptInterface
        fun savePassword(password: String) = onMicrosoftPage {
            typedPassword = password
            SavedLogin.savePassword(this@LoginActivity, password)
        }

        @JavascriptInterface
        fun passwordFilled() = onMicrosoftPage { passwordFilled = true }
    }

    // Every page in the WebView can call the bridge, so only the Microsoft login is listened to.
    private fun onMicrosoftPage(action: () -> Unit) {
        webView.post { if (!isDestroyed && MicrosoftLogin.isMicrosoftPage(webView.url)) action() }
    }

    private fun onLoggedIn() {
        done = true
        CookieManager.getInstance().flush()
        LoginLog.add(this, "logged in")
        LoginLog.microsoftCookies(this)
        SessionManager.setLoggedIn(this, true)
        // A fresh login: a background renewal may try again.
        SessionManager.setBackgroundNeedsAuthenticator(this, false)
        // The password typed here worked (and replaced the saved one if "Remember" is on), so
        // it may be filled in again. Without typing, the rejected saved password stays unused.
        if (typedPassword != null) SavedLogin.setPasswordRejected(this, false)
        SyncScheduler.updatePeriodic(this)
        SyncScheduler.syncNow(this, quiet = true) // the app shows the result itself
        Toast.makeText(this, R.string.login_done_toast, Toast.LENGTH_SHORT).show()
        finish()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && webView.canGoBack()) {
            webView.goBack()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onDestroy() {
        webView.destroy()
        super.onDestroy()
    }
}
