package com.example.librarysync.ui.components

import androidx.compose.runtime.Composable
import com.example.librarysync.domain.model.UbisoftSession

@Composable
actual fun UbisoftWebLoginDialog(
    loginUrl: String,
    onDismiss: () -> Unit,
    onSignedIn: (UbisoftSession) -> Unit,
    onError: (String) -> Unit,
) {
    onError("Ubisoft sign-in needs the phone's browser view.")
}
