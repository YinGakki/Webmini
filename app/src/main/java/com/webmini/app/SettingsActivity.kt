package com.webmini.app

import android.app.Activity
import android.app.role.RoleManager
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.IdRes
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import com.webmini.app.webview.UpdateChecker
import com.webmini.app.webview.WebViewManagerDialog

class SettingsActivity : Activity() {

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(AppLanguage.wrap(base))
    }

    private lateinit var checkUpdateButton: Button
    private lateinit var updateStatus: TextView

    private lateinit var proxyEnabledSwitch: MaterialSwitch
    private lateinit var proxyHost: EditText
    private lateinit var proxyPort: EditText
    private lateinit var proxyUser: EditText
    private lateinit var proxyPass: EditText
    private lateinit var proxyTestStatus: TextView
    private lateinit var languageValue: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.AppTheme)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        findViewById<Button>(R.id.assistant_button).setOnClickListener { openAssistantSettings() }
        findViewById<Button>(R.id.webview_manager_button).setOnClickListener { showWebViewManager() }
        findViewById<Button>(R.id.ai_studio_button).setOnClickListener {
            startActivity(Intent(this, com.rx.geminipro.MainActivity::class.java))
        }

        // Persists immediately; takes effect after "Apply & restart".
        bindPrefSwitch(R.id.webview_optimize_switch, App.PREF_WEBVIEW_OPTIMIZE, "Optimize WebView")
        // Off by default. MainActivity re-reads it whenever the loading screen
        // appears, so it applies on the next page load without a restart.
        bindPrefSwitch(R.id.loading_progress_switch, App.PREF_LOADING_PROGRESS, "Loading progress bar")
        bindTextSizeSlider()
        bindLanguage()
        bindProxySettings()

        checkUpdateButton = findViewById(R.id.check_update_button)
        updateStatus = findViewById(R.id.update_status)
        checkUpdateButton.setText(R.string.check_for_updates)
        checkUpdateButton.setOnClickListener { checkForUpdates() }

        findViewById<TextView>(R.id.about_version).text = appVersion

        // The toggles persist on their own. Save pending edits synchronously
        // before killing the process so changes are never lost.
        findViewById<Button>(R.id.apply_button).setOnClickListener {
            saveProxySettings(commit = true)
            restartApp()
        }

        // Remove any APK left over from the old in-app update flow.
        UpdateChecker.findDownloadedApk(this)?.delete()
    }

    /**
     * Android 10+ shows the system's own "set as default assistant" dialog (the assistant
     * role). Older versions, and a device that refuses the request, open the voice-input
     * settings screen, which holds the assistant picker. The role dialog must be started
     * for a result; the result itself is not needed.
     */
    @Suppress("DEPRECATION")
    private fun openAssistantSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = getSystemService(RoleManager::class.java)
            if (roleManager != null && roleManager.isRoleAvailable(RoleManager.ROLE_ASSISTANT)) {
                try {
                    startActivityForResult(
                        roleManager.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT),
                        REQUEST_ASSISTANT_ROLE
                    )
                    return
                } catch (t: Exception) {
                    Log.w(TAG, "assistant role request failed", t)
                }
            }
        }
        try {
            startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS))
        } catch (t: Exception) {
            Log.w(TAG, "voice input settings unavailable", t)
            Toast.makeText(this, R.string.assistant_settings_unavailable, Toast.LENGTH_LONG).show()
        }
    }

    private fun showWebViewManager() {
        lateinit var dialog: WebViewManagerDialog
        dialog = WebViewManagerDialog(this, DialogInterface.OnDismissListener {
            if (dialog.changedWebView()) {
                Toast.makeText(this, R.string.webview_restart_required, Toast.LENGTH_LONG).show()
                restartApp()
            }
        })
        dialog.show()
    }

    private fun bindPrefSwitch(@IdRes id: Int, key: String, label: String) {
        findViewById<MaterialSwitch>(id).apply {
            isChecked = appPrefs.getBoolean(key, false)
            setOnCheckedChangeListener { _, checked ->
                appPrefs.edit().putBoolean(key, checked).commit()
                Log.i(TAG, "$label -> $checked")
            }
        }
    }

    /**
     * Page text size. Each step is saved at once; MainActivity applies it when it comes back
     * to the front, so no restart is needed.
     */
    private fun bindTextSizeSlider() {
        val slider = findViewById<Slider>(R.id.text_size_slider)
        val valueLabel = findViewById<TextView>(R.id.text_size_value)
        slider.valueFrom = TEXT_ZOOM_MIN.toFloat()
        slider.valueTo = TEXT_ZOOM_MAX.toFloat()
        slider.stepSize = TEXT_ZOOM_STEP.toFloat()
        slider.value = textZoomPercent.toFloat()
        slider.setLabelFormatter { getString(R.string.text_size_value, it.toInt()) }
        valueLabel.text = getString(R.string.text_size_value, textZoomPercent)
        slider.addOnChangeListener { _, value, fromUser ->
            val percent = value.toInt()
            valueLabel.text = getString(R.string.text_size_value, percent)
            if (fromUser) appPrefs.edit().putInt(App.PREF_TEXT_ZOOM, percent).apply()
        }
    }

    private fun bindProxySettings() {
        val prefs = appPrefs
        proxyEnabledSwitch = findViewById(R.id.proxy_enabled_switch)
        proxyHost = findViewById(R.id.proxy_host_input)
        proxyPort = findViewById(R.id.proxy_port_input)
        proxyUser = findViewById(R.id.proxy_user_input)
        proxyPass = findViewById(R.id.proxy_pass_input)
        proxyTestStatus = findViewById(R.id.proxy_test_status)
        findViewById<Button>(R.id.proxy_test_button).setOnClickListener { testProxy() }

        proxyEnabledSwitch.isChecked = prefs.getBoolean(ProxySettings.PREF_PROXY_ENABLED, false)
        proxyHost.setText(prefs.getString(ProxySettings.PREF_PROXY_HOST, ""))
        proxyPort.setText(prefs.getString(ProxySettings.PREF_PROXY_PORT, "7890"))
        proxyUser.setText(prefs.getString(ProxySettings.PREF_PROXY_USER, ""))
        proxyPass.setText(prefs.getString(ProxySettings.PREF_PROXY_PASS, ""))

        proxyEnabledSwitch.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(ProxySettings.PREF_PROXY_ENABLED, checked).commit()
            saveProxySettings(commit = true)
            reloadProxyLive()
        }
    }

    private fun bindLanguage() {
        languageValue = findViewById(R.id.language_value)
        languageValue.text = AppLanguage.label(this, AppLanguage.tag(this))
        findViewById<android.view.View>(R.id.language_row).setOnClickListener { showLanguageDialog() }
    }

    private fun showLanguageDialog() {
        val current = AppLanguage.tag(this)
        val labels = AppLanguage.options.map { AppLanguage.label(this, it) }.toTypedArray()
        val checked = AppLanguage.options.indexOf(current).coerceAtLeast(0)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.language_title)
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                dialog.dismiss()
                val selected = AppLanguage.options[which]
                if (selected != current) {
                    appPrefs.edit().putString(AppLanguage.PREF_LANGUAGE, selected).commit()
                    restartApp()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun testProxy() {
        val host = proxyHost.text.toString().trim()
        val port = proxyPort.text.toString().trim().toIntOrNull() ?: 0
        if (host.isEmpty() || port !in 1..65535) {
            proxyTestStatus.text = getString(R.string.proxy_test_invalid)
            return
        }
        proxyTestStatus.text = getString(R.string.proxy_test_running)
        ProxyTester.test(host, port, proxyUser.text.toString().trim(), proxyPass.text.toString()) { ok, msg ->
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    proxyTestStatus.text = if (ok) {
                        getString(R.string.proxy_test_ok, msg)
                    } else {
                        getString(R.string.proxy_test_failed, msg)
                    }
                }
            }
        }
    }

    private fun saveProxySettings(commit: Boolean = false) {
        if (!::proxyHost.isInitialized) return
        val editor = appPrefs.edit()
            .putBoolean(ProxySettings.PREF_PROXY_ENABLED, proxyEnabledSwitch.isChecked)
            .putString(ProxySettings.PREF_PROXY_HOST, proxyHost.text.toString().trim())
            .putString(ProxySettings.PREF_PROXY_PORT, proxyPort.text.toString().trim())
            .putString(ProxySettings.PREF_PROXY_USER, proxyUser.text.toString().trim())
            .putString(ProxySettings.PREF_PROXY_PASS, proxyPass.text.toString())
        if (commit) editor.commit() else editor.apply()
    }

    private fun reloadProxyLive() {
        runCatching {
            LocalProxy.start(applicationContext)
            com.rx.geminipro.AiDownloadProxy.port = LocalProxy.port
            WebViewProxy.apply()
        }.onFailure { Log.e(TAG, "live proxy reload failed", it) }
    }

    override fun onPause() {
        super.onPause()
        saveProxySettings(commit = true)
        reloadProxyLive()
    }

    private fun checkForUpdates() {
        updateStatus.setText(R.string.update_checking)
        checkUpdateButton.isEnabled = false
        UpdateChecker.checkForUpdates(appVersion) { updateAvailable, latestVersion, releaseUrl, errorMessage ->
            runOnUiThread { showUpdateResult(updateAvailable, latestVersion, releaseUrl, errorMessage) }
        }
    }

    private fun showUpdateResult(
        updateAvailable: Boolean,
        latestVersion: String,
        releaseUrl: String?,
        errorMessage: String?
    ) {
        checkUpdateButton.isEnabled = true
        when {
            errorMessage != null -> updateStatus.text = if (errorMessage == "No releases found") {
                getString(R.string.update_no_releases)
            } else {
                getString(R.string.update_check_failed, errorMessage)
            }
            !updateAvailable || releaseUrl == null ->
                updateStatus.text = getString(R.string.update_up_to_date) + " (v$appVersion)"
            else -> {
                updateStatus.text = getString(R.string.update_available, latestVersion)
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.update_available_title)
                    .setMessage(getString(R.string.update_available_message, latestVersion))
                    .setPositiveButton(R.string.open) { _, _ -> openInBrowser(releaseUrl) }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            }
        }
    }

    private val appVersion: String
        @Suppress("DEPRECATION")
        get() = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "0"
        } catch (e: PackageManager.NameNotFoundException) {
            "0"
        }

    private companion object {
        const val TAG = "SettingsActivity"
        const val REQUEST_ASSISTANT_ROLE = 1
    }
}
