package com.example.librarysync.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp

/**
 * Ubisoft Connect sign-in.
 *
 * Connect's web login does not hand a usable ticket back to anything but Ubisoft's own clients,
 * so the app asks for the account once and exchanges it for a session ticket. The password is sent
 * to Ubisoft over HTTPS and dropped; only the ticket is stored, and the sign-in is repeated when
 * that ticket expires.
 *
 * When the account has two-step verification on, the second stage asks for the code.
 */
@Composable
fun UbisoftLoginDialog(
    twoFactorPending: Boolean,
    twoFactorHint: String?,
    onDismiss: () -> Unit,
    onSubmit: (email: String, password: String) -> Unit,
    onSubmitCode: (code: String) -> Unit,
) {
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }
    var code by remember { mutableStateOf("") }

    if (twoFactorPending) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { ConnectSheetHeader("Ubisoft") },
            text = {
                Column {
                    Text(
                        text = twoFactorHint?.takeIf { it.isNotBlank() }?.let { hint ->
                            "Ubisoft sent a verification code to your " + hint +
                                ". Enter it to finish connecting."
                        } ?: "Ubisoft wants a verification code to finish connecting. Enter the code it sent you.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = code,
                        onValueChange = { code = it.filter { ch -> ch.isDigit() } },
                        label = { Text("Code") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth().semantics {
                        contentType = ContentType.Username
                    },
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { onSubmitCode(code) }, enabled = code.length >= 4) {
                    Text("Finish")
                }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        )
        return
    }

    val canSubmit = email.isNotBlank() && password.isNotBlank()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { ConnectSheetHeader("Ubisoft") },
        text = {
            Column {
                LocalOnlyDisclaimer("Ubisoft")
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = email,
                    onValueChange = { email = it },
                    label = { Text("Ubisoft email") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    modifier = Modifier.fillMaxWidth().semantics {
                    contentType = ContentType.Username
                },
                )
                Spacer(Modifier.height(8.dp))
OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Password") },
                    singleLine = true,
                    visualTransformation = if (passwordVisible) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth().semantics {
                        contentType = ContentType.Password
                    },
                    trailingIcon = {
                        IconButton(onClick = { passwordVisible = !passwordVisible }) {
                            Icon(
                                imageVector = if (passwordVisible) {
                                    Icons.Rounded.VisibilityOff
                                } else {
                                    Icons.Rounded.Visibility
                                },
                                contentDescription = if (passwordVisible) "Hide password" else "Show password",
                            )
                        }
                    },
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSubmit(email.trim(), password) },
                enabled = canSubmit,
            ) { Text("Sign in") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
