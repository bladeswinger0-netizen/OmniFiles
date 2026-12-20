package com.omnifiles.feature.viewer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

internal const val VIEW_LIMIT = 2 * 1024 * 1024 // read at most 2 MB
internal const val EDIT_LIMIT = 512 * 1024      // editing only for files up to 512 KB

@Stable
internal class TextEditorState {
    var original by mutableStateOf<String?>(null)
    var content by mutableStateOf("")
    var truncated by mutableStateOf(false)
    var editing by mutableStateOf(false)
    val loaded get() = original != null
    val dirty get() = loaded && content != original
}

internal suspend fun TextEditorState.load(file: File) {
    val (text, cut) = withContext(Dispatchers.IO) {
        file.inputStream().use { ins ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var left = VIEW_LIMIT
            while (left > 0) {
                val n = ins.read(buf, 0, minOf(buf.size, left))
                if (n < 0) break
                out.write(buf, 0, n)
                left -= n
            }
            String(out.toByteArray(), Charsets.UTF_8) to (left == 0 && ins.read() >= 0)
        }
    }
    original = text; content = text; truncated = cut
}

@Composable
internal fun TextContent(editor: TextEditorState) {
    val mono = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
    if (editor.editing) {
        TextField(
            value = editor.content,
            onValueChange = { editor.content = it },
            textStyle = mono,
            modifier = Modifier.fillMaxSize(),
        )
        return
    }
    val lines = remember(editor.original) { editor.content.lines() }
    Column(Modifier.fillMaxSize()) {
        if (editor.truncated) {
            Text(
                "Showing the first 2 MB. This file is larger.",
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.fillMaxWidth().padding(8.dp),
            )
        }
        SelectionContainer {
            LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(0.dp)) {
                itemsIndexed(lines) { i, line ->
                    Row(Modifier.padding(horizontal = 8.dp)) {
                        Text(
                            "${i + 1}", style = mono, color = MaterialTheme.colorScheme.outline,
                            textAlign = TextAlign.End, modifier = Modifier.width(44.dp).padding(end = 8.dp),
                        )
                        Text(line, style = mono)
                    }
                }
            }
        }
    }
}
