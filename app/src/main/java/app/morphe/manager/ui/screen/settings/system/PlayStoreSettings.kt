/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-manager
 */

package app.morphe.manager.ui.screen.settings.system

import androidx.compose.foundation.layout.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.morphe.manager.R
import app.morphe.manager.domain.manager.PlayAuthMode
import app.morphe.manager.domain.manager.PreferencesManager
import app.morphe.manager.domain.play.PlayAuthResult
import app.morphe.manager.domain.play.PlayStoreService
import app.morphe.manager.notification.UserMessages
import app.morphe.manager.ui.screen.shared.*
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.*
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/**
 * Settings subpage for the built-in Google Play (Aurora/gplayapi) APK downloader and the
 * in-app WebView fallback.
 */
@Composable
fun PlayStoreSettings(
    prefs: PreferencesManager = koinInject(),
    playStoreService: PlayStoreService = koinInject(),
    messages: UserMessages = koinInject()
) {
    val scope = rememberCoroutineScope()
    val enabled by prefs.playDownloadEnabled.getAsState()
    val authMode by prefs.playAuthMode.getAsState()
    val accountEmail by prefs.playAccountEmail.getAsState()
    val profileId by prefs.playDeviceProfileId.getAsState()
    val autoFallbackWebView by prefs.autoFallbackToWebView.getAsState()

    var showGoogleLogin by remember { mutableStateOf(false) }
    var showAasLogin by remember { mutableStateOf(false) }
    var showProfilePicker by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }

    val profiles = remember { playStoreService.availableDeviceProfiles() }
    val activeProfile = profiles.firstOrNull { it.id == profileId } ?: playStoreService.selectedDeviceProfile()

    if (showGoogleLogin) {
        GooglePlayLoginDialog(
            onCredentialsCaptured = { email, oauthToken ->
                showGoogleLogin = false
                busy = true
                scope.launch {
                    val result = playStoreService.signInWithOAuth(email, oauthToken)
                    busy = false
                    when (result) {
                        is PlayAuthResult.Success -> messages.show("Signed in as ${result.email}")
                        is PlayAuthResult.Error -> messages.show("Sign-in failed: ${result.reason}", long = true)
                    }
                }
            },
            onDismiss = { showGoogleLogin = false }
        )
    }

    DialogHost(visible = showAasLogin) {
        AasTokenLoginDialog(
            onSubmit = { email, aasToken ->
                showAasLogin = false
                busy = true
                scope.launch {
                    val result = playStoreService.signInWithAasToken(email, aasToken)
                    busy = false
                    when (result) {
                        is PlayAuthResult.Success -> messages.show("Signed in as ${result.email}")
                        is PlayAuthResult.Error -> messages.show("Sign-in failed: ${result.reason}", long = true)
                    }
                }
            },
            onDismiss = { showAasLogin = false }
        )
    }

    DialogHost(visible = showProfilePicker) {
        AppDialog(
            onDismissRequest = { showProfilePicker = false },
            title = stringResource(R.string.play_store_device_profile_title),
            description = stringResource(R.string.play_store_device_profile_desc),
            footer = {
                AppDialogButtonRow(
                    primaryText = stringResource(R.string.close),
                    onPrimaryClick = { showProfilePicker = false }
                )
            }
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(Defaults.SpaceSmall)) {
                SettingsGroup {
                    profiles.forEach { profile ->
                        RadioSelectionCard(
                            selected = profile.id == activeProfile.id,
                            onSelect = {
                                scope.launch { prefs.playDeviceProfileId.update(profile.id) }
                                showProfilePicker = false
                            },
                            title = profile.name,
                            description = profile.id
                        )
                    }
                }
            }
        }
    }

    SettingsColumn {
        SettingsGroup {
            SettingsSwitchItem(
                checked = enabled,
                onToggle = { scope.launch { prefs.playDownloadEnabled.update(!enabled) } },
                icon = MaterialSymbols.Rounded.Download,
                title = stringResource(R.string.play_store_enabled_title),
                subtitle = stringResource(R.string.play_store_enabled_desc)
            )

            SettingsSwitchItem(
                checked = autoFallbackWebView,
                onToggle = { scope.launch { prefs.autoFallbackToWebView.update(!autoFallbackWebView) } },
                icon = MaterialSymbols.Rounded.Public,
                title = stringResource(R.string.play_store_auto_webview_title),
                subtitle = stringResource(R.string.play_store_auto_webview_desc)
            )
        }

        SettingsGroup {
            SettingsItem(
                onClick = { scope.launch { prefs.playAuthMode.update(PlayAuthMode.ANONYMOUS) } },
                title = stringResource(R.string.play_store_mode_anonymous),
                subtitle = stringResource(R.string.play_store_mode_anonymous_desc),
                leadingContent = { ThemedIcon(icon = MaterialSymbols.Rounded.Shield) },
                trailingContent = {
                    if (authMode == PlayAuthMode.ANONYMOUS) {
                        ThemedIcon(icon = MaterialSymbols.Rounded.Check)
                    }
                }
            )
            SettingsItem(
                onClick = { scope.launch { prefs.playAuthMode.update(PlayAuthMode.ACCOUNT) } },
                title = stringResource(R.string.play_store_mode_account),
                subtitle = if (accountEmail.isNotBlank()) {
                    stringResource(R.string.play_store_signed_in_as, accountEmail)
                } else {
                    stringResource(R.string.play_store_mode_account_desc)
                },
                leadingContent = { ThemedIcon(icon = MaterialSymbols.Rounded.Person) },
                trailingContent = {
                    if (authMode == PlayAuthMode.ACCOUNT) {
                        ThemedIcon(icon = MaterialSymbols.Rounded.Check)
                    }
                }
            )
        }

        if (busy) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.Center
            ) {
                CircularProgressIndicator(modifier = Modifier.size(28.dp))
            }
        }

        SettingsGroup {
            if (authMode == PlayAuthMode.ACCOUNT) {
                SettingsItem(
                    onClick = { showGoogleLogin = true },
                    enabled = !busy,
                    title = if (accountEmail.isNotBlank()) {
                        stringResource(R.string.play_store_switch_account)
                    } else {
                        stringResource(R.string.play_store_sign_in_google)
                    },
                    subtitle = stringResource(R.string.play_store_sign_in_google_desc),
                    leadingContent = { ThemedIcon(icon = MaterialSymbols.Rounded.Login) }
                )

                SettingsItem(
                    onClick = { showAasLogin = true },
                    enabled = !busy,
                    title = stringResource(R.string.play_store_aas_login_title),
                    subtitle = stringResource(R.string.play_store_aas_login_short_desc),
                    leadingContent = { ThemedIcon(icon = MaterialSymbols.Rounded.Key) }
                )

                if (accountEmail.isNotBlank()) {
                    SettingsItem(
                        onClick = {
                            busy = true
                            scope.launch {
                                playStoreService.signOut()
                                busy = false
                                messages.show("Signed out of Google Play")
                            }
                        },
                        enabled = !busy,
                        title = stringResource(R.string.play_store_sign_out),
                        subtitle = accountEmail,
                        leadingContent = { ThemedIcon(icon = MaterialSymbols.Rounded.Logout) }
                    )
                }
            }

            SettingsItem(
                onClick = {
                    busy = true
                    scope.launch {
                        val result = playStoreService.verifySession()
                        busy = false
                        when (result) {
                            is PlayAuthResult.Success -> messages.show("Play connection OK (${result.email})")
                            is PlayAuthResult.Error -> messages.show("Check failed: ${result.reason}", long = true)
                        }
                    }
                },
                enabled = !busy,
                title = stringResource(R.string.play_store_verify_session),
                subtitle = stringResource(R.string.play_store_verify_session_desc),
                leadingContent = { ThemedIcon(icon = MaterialSymbols.Rounded.Verified) }
            )

            SettingsItem(
                onClick = { showProfilePicker = true },
                title = stringResource(R.string.play_store_device_profile_title),
                subtitle = "${activeProfile.name} (${activeProfile.id})",
                leadingContent = { ThemedIcon(icon = MaterialSymbols.Rounded.Phone_android) }
            )
        }

        SettingsFooter(
            text = stringResource(R.string.play_store_footer_warning),
            tone = SemanticTone.Warning
        )
    }
}
