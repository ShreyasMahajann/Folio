package com.shreyas.pdfreader.ui.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.shreyas.pdfreader.data.SyncState

/** Sign in with the address and the password of the reader's own website, or see how the sync goes. */
@Composable
fun SyncDialog(
    state: SyncState,
    onSignIn: (site: String, password: String) -> Boolean,
    onSyncNow: () -> Unit,
    onSignOut: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (state.site != null) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("Sync") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(state.site.removePrefix("https://"))
                    Text(if (state.running) "Syncing…" else state.message ?: "Signed in")
                }
            },
            confirmButton = {
                Row {
                    TextButton(onClick = onSignOut) { Text("Sign out") }
                    TextButton(onClick = onSyncNow, enabled = !state.running) { Text("Sync now") }
                }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        )
        return
    }
    var site by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Sync your devices") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Optional. Keeps your books and your page the same on all your devices, through your own website.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                OutlinedTextField(
                    value = site,
                    onValueChange = {
                        site = it
                        wrong = false
                    },
                    label = { Text("Website address") },
                    isError = wrong,
                    supportingText = if (wrong) ({ Text("This is not a website address") }) else null,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Password") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { wrong = !onSignIn(site, password) },
                enabled = site.isNotBlank() && password.isNotEmpty(),
            ) { Text("Sign in") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
