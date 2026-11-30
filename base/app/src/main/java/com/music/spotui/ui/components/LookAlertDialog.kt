package com.music.spotui.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.music.spotui.ui.immersive.sheets.ImmersiveAlertDialog

/** Glass alert dialog used by shared screens and sheets. */
@Composable
fun LookAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    @Suppress("UNUSED_PARAMETER") containerColor: Color,
    dismissButton: (@Composable () -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
) {
    ImmersiveAlertDialog(onDismissRequest, confirmButton, dismissButton, icon, title, text)
}
