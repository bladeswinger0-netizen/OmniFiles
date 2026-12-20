package com.omnifiles.feature.viewer

import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.pdf.ExperimentalPdfApi
import androidx.pdf.PdfDocument
import androidx.pdf.PdfPasswordException
import androidx.pdf.SandboxedPdfLoader
import androidx.pdf.compose.PdfViewer
import androidx.pdf.compose.rememberPdfViewerState
import java.io.File

/**
 * Jetpack PDF (androidx.pdf) Compose viewer: rendering runs in a sandboxed service,
 * with text selection, search-ready fast scroll and password-protected document support.
 */
@OptIn(ExperimentalPdfApi::class)
@Composable
internal fun PdfContent(file: File) {
    val ctx = LocalContext.current
    val loader = remember { SandboxedPdfLoader(ctx) }
    val viewerState = rememberPdfViewerState()
    var doc by remember { mutableStateOf<PdfDocument?>(null) }
    var password by remember { mutableStateOf<String?>(null) }
    var askPassword by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(file, password) {
        runCatching {
            val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            try {
                loader.openDocument(Uri.fromFile(file), pfd, password)
            } catch (t: Throwable) {
                pfd.close(); throw t
            }
        }.onSuccess { doc = it; askPassword = false }
            .onFailure { if (it is PdfPasswordException) askPassword = true else error = it.message ?: "Can't open this PDF" }
    }
    DisposableEffect(doc) {
        val d = doc
        onDispose { runCatching { d?.close() } }
    }

    Box(Modifier.fillMaxSize()) {
        when {
            error != null -> Text(error!!, Modifier.align(Alignment.Center))
            doc == null && !askPassword -> CircularProgressIndicator(Modifier.align(Alignment.Center))
            else -> PdfViewer(pdfDocument = doc, state = viewerState, modifier = Modifier.fillMaxSize())
        }
    }

    if (askPassword) {
        var input by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Password required") },
            text = {
                OutlinedTextField(
                    value = input, onValueChange = { input = it }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    supportingText = { if (password != null) Text("Wrong password, try again") },
                )
            },
            confirmButton = { TextButton(onClick = { password = input }) { Text("Open") } },
        )
    }
}
