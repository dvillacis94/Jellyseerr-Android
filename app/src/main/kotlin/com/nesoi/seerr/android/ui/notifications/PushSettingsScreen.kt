package com.nesoi.seerr.android.ui.notifications

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nesoi.seerr.android.R
import com.nesoi.seerr.android.core.Permission
import com.nesoi.seerr.android.notifications.NotificationSettingsModel
import com.nesoi.seerr.android.push.PushModel
import com.nesoi.seerr.android.push.PushStatus
import kotlinx.coroutines.launch

/** Profile › Notifications › Push Notifications: pushes to this phone through the server's push relay. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PushSettingsScreen(push: PushModel, notifications: NotificationSettingsModel, canChooseRelay: Boolean, onBack: () -> Unit) {
    val state by push.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var address by remember { mutableStateOf(state.customRelay?.toString().orEmpty()) }
    val isBusy = state.status == PushStatus.Connecting || state.isDiscovering
    val canTurnOn = canChooseRelay || state.relay != null
    val kinds = remember(notifications) { notifications.pushKinds() }
    val isIssueManager = notifications.user.has(Permission.MANAGE_ISSUES)
    LaunchedEffect(push) { push.rediscoverIfNeeded() }

    // Android 13 and later ask before notifications can be shown; the model checks the answer.
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        scope.launch { push.enable(if (canChooseRelay) address else null) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.push_title)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.list_back)) } },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.push_toggle), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                Switch(
                    checked = state.isEnabled || state.status == PushStatus.Connecting,
                    enabled = !(isBusy && !state.isEnabled) && (state.isEnabled || canTurnOn),
                    onCheckedChange = { on ->
                        if (!on) {
                            scope.launch { push.disable() }
                        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            scope.launch { push.enable(if (canChooseRelay) address else null) }
                        }
                    },
                )
            }
            Status(state.status, state.failure, onOpenSettings = {
                context.startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            })
            Text(
                when {
                    state.isDiscovering -> stringResource(R.string.push_looking)
                    state.relay == null && !canChooseRelay -> PushModel.NOT_SET_UP
                    else -> stringResource(R.string.push_footer)
                },
                Modifier.padding(16.dp, 4.dp, 16.dp, 16.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (canChooseRelay) {
                HorizontalDivider()
                Text(stringResource(R.string.push_relay_header), Modifier.padding(16.dp, 16.dp, 16.dp, 4.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = address,
                        onValueChange = { address = it },
                        label = { Text(stringResource(R.string.push_relay_field)) },
                        placeholder = { Text(state.discoveredRelay?.toString() ?: "https://push.example.com") },
                        singleLine = true,
                        enabled = !isBusy,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        isError = state.relayError != null,
                        supportingText = state.relayError?.let { error -> { Text(error) } },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (state.isEnabled) {
                        TextButton(onClick = { scope.launch { push.changeRelay(address) } }, enabled = !isBusy) { Text(stringResource(R.string.push_relay_apply)) }
                    }
                }
                Text(
                    state.discoveredRelay?.let { stringResource(R.string.push_relay_footer_found, it.toString()) } ?: stringResource(R.string.push_relay_footer_none),
                    Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (state.isEnabled && state.status == PushStatus.On) {
                HorizontalDivider()
                Text(stringResource(R.string.push_notify_about), Modifier.padding(16.dp, 16.dp, 16.dp, 4.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                state.preferencesError?.let { Text(it, Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                kinds.forEach { kind ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(kind.title), style = MaterialTheme.typography.bodyLarge)
                            Text(stringResource(kind.description(isIssueManager)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = kind.isOn(state.types), onCheckedChange = { on -> scope.launch { push.set(kind, on) } })
                    }
                }
            }
        }
    }
}

@Composable
private fun Status(status: PushStatus, failure: String?, onOpenSettings: () -> Unit) {
    when (status) {
        PushStatus.Off -> Unit
        PushStatus.Connecting -> Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.push_connecting), color = MaterialTheme.colorScheme.onSurfaceVariant)
            CircularProgressIndicator(Modifier.padding(4.dp), strokeWidth = 2.dp)
        }
        PushStatus.On -> Text(stringResource(R.string.push_on_status), Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.primary)
        PushStatus.PermissionDenied -> Column(Modifier.padding(horizontal = 16.dp)) {
            Text(stringResource(R.string.push_permission_denied), color = MaterialTheme.colorScheme.error)
            TextButton(onClick = onOpenSettings) { Text(stringResource(R.string.push_open_settings)) }
        }
        PushStatus.Failed -> Text(failure.orEmpty(), Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error)
    }
}
