package com.omnifiles.feature.office

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateSetOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipException

enum class OfficeKind {
    DOCX, XLSX, PPTX, ODT, ODS, ODP;

    companion object {
        fun fromName(name: String): OfficeKind? = when (name.substringAfterLast('.', "").lowercase()) {
            "docx", "docm", "dotx" -> DOCX
            "xlsx", "xlsm" -> XLSX
            "pptx", "pptm", "ppsx" -> PPTX
            "odt", "ott" -> ODT
            "ods", "ots" -> ODS
            "odp", "otp" -> ODP
            else -> null
        }
    }
}

private sealed interface Loaded {
    data class Doc(val doc: DocxDocument) : Loaded
    data class Sheets(val workbook: XlsxWorkbook) : Loaded
    data class Ods(val workbook: OdsWorkbook) : Loaded
    data class Slides(val deck: PptxDocument) : Loaded
}

private fun load(file: File, kind: OfficeKind): Loaded {
    val pkg = OoxmlPackage.open(file)
    return when (kind) {
        OfficeKind.DOCX -> pkg.use { Loaded.Doc(DocxReader.read(it)) }
        OfficeKind.PPTX -> pkg.use { Loaded.Slides(PptxReader.read(it)) }
        OfficeKind.XLSX -> try {
            Loaded.Sheets(XlsxWorkbook.open(pkg)) // stays open: sheets are parsed on demand
        } catch (t: Throwable) {
            pkg.close(); throw t
        }
        OfficeKind.ODT -> pkg.use { OdfReader.requireOdf(it); Loaded.Doc(OdfReader.readText(it)) }
        OfficeKind.ODS -> pkg.use { OdfReader.requireOdf(it); Loaded.Ods(OdfReader.readSheets(it)) }
        OfficeKind.ODP -> pkg.use { OdfReader.requireOdf(it); Loaded.Slides(OdfReader.readSlides(it)) }
    }
}

private fun friendly(t: Throwable): String = when (t) {
    is LegacyOrEncryptedException -> t.message.orEmpty()
    is ZipException -> "This file is damaged or isn't a valid Office document."
    else -> t.message ?: "Couldn't open this document."
}

/**
 * Office / OpenDocument viewer. Word (.docx) text and Excel (.xlsx) cells are editable when [canEdit];
 * edits are staged in memory and [session] exposes Save and the unsaved-changes state to the host screen.
 */
@Composable
fun OfficeContent(
    file: File,
    kind: OfficeKind,
    session: OfficeSession,
    canEdit: Boolean,
    onMessage: (String) -> Unit,
) {
    val revision = session.revision
    var result by remember(file, revision) { mutableStateOf<Result<Loaded>?>(null) }
    LaunchedEffect(file, revision) { result = withContext(Dispatchers.Default) { runCatching { load(file, kind) } } }
    DisposableEffect(file, revision) { onDispose { (result?.getOrNull() as? Loaded.Sheets)?.workbook?.close() } }

    val r = result
    when {
        r == null -> Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
        r.isFailure -> Box(Modifier.fillMaxSize().padding(24.dp), Alignment.Center) {
            Text(friendly(r.exceptionOrNull()!!), textAlign = TextAlign.Center)
        }
        else -> when (val l = r.getOrThrow()) {
            is Loaded.Doc -> DocxView(
                file, l.doc, session,
                canEdit = canEdit && (kind == OfficeKind.DOCX || kind == OfficeKind.ODT),
                structural = kind == OfficeKind.DOCX, // insert/delete paragraphs: Word only
            )
            is Loaded.Sheets -> XlsxView(file, l.workbook, session, canEdit, onMessage)
            is Loaded.Ods -> OdsView(l.workbook)
            is Loaded.Slides -> PptxView(file, l.deck, session, canEdit && (kind == OfficeKind.PPTX || kind == OfficeKind.ODP), isOdp = kind == OfficeKind.ODP)
        }
    }
}

// ---------------------------------------------------------------- shared bits

@Composable
private fun EditTextDialog(
    title: String,
    initial: String,
    multiline: Boolean,
    warning: String? = null,
    extra: List<Pair<String, () -> Unit>> = emptyList(),
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                OutlinedTextField(
                    value = text, onValueChange = { text = it },
                    singleLine = !multiline, minLines = if (multiline) 3 else 1, maxLines = if (multiline) 10 else 1,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (warning != null) Text(warning, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelMedium)
                if (extra.isNotEmpty()) Row(Modifier.padding(top = 4.dp)) {
                    extra.forEach { (label, action) -> TextButton(onClick = action) { Text(label) } }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(text) }) { Text("Apply") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun HintBanner(text: String, modifier: Modifier = Modifier) {
    Surface(modifier, color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.small) {
        Text(text, Modifier.fillMaxWidth().padding(10.dp), style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun SheetTabs(names: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    if (names.size < 2) return
    LazyRow(contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        itemsIndexed(names) { i, name ->
            FilterChip(selected = i == selected, onClick = { onSelect(i) }, label = { Text(name, maxLines = 1) })
        }
    }
}

// ---------------------------------------------------------------- DOCX / ODT

@Stable
private class DocPending {
    val texts = mutableStateMapOf<Int, String>()
    val deletes = mutableStateSetOf<Int>()
    val inserts = mutableStateMapOf<Int, List<String>>()
    val count get() = texts.size + deletes.size + inserts.values.sumOf { it.size }
    fun clear() { texts.clear(); deletes.clear(); inserts.clear() }
    fun snapshot() = DocEdits(texts.toMap(), inserts.toMap(), deletes.toSet())
}

@Composable
private fun DocxView(file: File, doc: DocxDocument, session: OfficeSession, canEdit: Boolean, structural: Boolean) {
    val pending = remember { DocPending() }
    var editing by remember { mutableStateOf<DocParagraph?>(null) }
    var inserting by remember { mutableStateOf<Int?>(null) }
    var editingInsert by remember { mutableStateOf<Pair<Int, Int>?>(null) }

    LaunchedEffect(pending.count) { session.dirty = pending.count > 0 }
    DisposableEffect(pending) {
        session.saver = {
            val edits = pending.snapshot()
            withContext(Dispatchers.IO) { if (structural) saveDocx(file, edits) else saveOdf(file, edits.text) }
            pending.clear()
        }
        onDispose { session.saver = null }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (canEdit) item {
            HintBanner(
                if (structural) "Tap a paragraph to edit, insert below or delete. Paragraphs with links, fields or pictures are read-only."
                else "Tap a paragraph to edit its text. Formatting inside it is unified. Paragraphs with links, fields, notes or pictures are read-only.",
            )
        }
        items(doc.blocks) { b ->
            when (b) {
                is DocBlock.Para -> ParagraphView(b.p, canEdit, pending, { editing = it }) { a, i -> editingInsert = a to i }
                is DocBlock.Table -> TableView(b, canEdit, pending, { editing = it }) { a, i -> editingInsert = a to i }
            }
        }
        if (doc.truncated) item { Text("Preview truncated: this document is very long.", style = MaterialTheme.typography.labelMedium) }
    }

    editing?.let { p ->
        val deleted = p.index in pending.deletes
        EditTextDialog(
            title = "Paragraph",
            initial = pending.texts[p.index] ?: p.plainText(),
            multiline = true,
            warning = if (p.runs.size > 1) "Formatting inside this paragraph will be unified." else null,
            extra = if (!structural) emptyList() else buildList {
                add("Insert below" to { inserting = p.index; editing = null })
                if (!p.inTable) add(
                    (if (deleted) "Restore" else "Delete") to {
                        if (deleted) pending.deletes.remove(p.index) else { pending.deletes.add(p.index); pending.texts.remove(p.index) }
                        editing = null
                    },
                )
            },
            onDismiss = { editing = null },
            onConfirm = { text ->
                pending.deletes.remove(p.index)
                if (text == p.plainText()) pending.texts.remove(p.index) else pending.texts[p.index] = text
                editing = null
            },
        )
    }

    inserting?.let { anchor ->
        EditTextDialog(
            title = "New paragraph",
            initial = "",
            multiline = true,
            onDismiss = { inserting = null },
            onConfirm = { text ->
                if (text.isNotBlank()) pending.inserts[anchor] = pending.inserts[anchor].orEmpty() + text
                inserting = null
            },
        )
    }

    editingInsert?.let { (anchor, pos) ->
        val list = pending.inserts[anchor].orEmpty()
        fun store(updated: List<String>) { if (updated.isEmpty()) pending.inserts.remove(anchor) else pending.inserts[anchor] = updated }
        EditTextDialog(
            title = "New paragraph",
            initial = list.getOrElse(pos) { "" },
            multiline = true,
            extra = listOf("Remove" to { store(list.filterIndexed { i, _ -> i != pos }); editingInsert = null }),
            onDismiss = { editingInsert = null },
            onConfirm = { text ->
                store(if (text.isBlank()) list.filterIndexed { i, _ -> i != pos } else list.mapIndexed { i, s -> if (i == pos) text else s })
                editingInsert = null
            },
        )
    }
}

private fun Align.toTextAlign() = when (this) {
    Align.START -> TextAlign.Start
    Align.CENTER -> TextAlign.Center
    Align.END -> TextAlign.End
    Align.JUSTIFY -> TextAlign.Justify
}

/** Document colors are kept unless they'd vanish on the current background (near-black / near-white). */
private fun DocRun.spanStyle(heading: Int): SpanStyle {
    val c = color?.let { Color(it) }?.takeIf { it.luminance() in 0.12f..0.88f } ?: Color.Unspecified
    val deco = listOfNotNull(TextDecoration.Underline.takeIf { underline }, TextDecoration.LineThrough.takeIf { strike })
    return SpanStyle(
        fontWeight = if (bold || heading > 0) FontWeight.Bold else null,
        fontStyle = if (italic) FontStyle.Italic else null,
        textDecoration = if (deco.isEmpty()) null else TextDecoration.combine(deco),
        color = c,
        fontSize = if (heading == 0 && sizeSp != null) sizeSp.sp else TextUnit.Unspecified,
    )
}

@Composable
private fun ParagraphView(
    p: DocParagraph,
    canEdit: Boolean,
    pending: DocPending,
    onEdit: (DocParagraph) -> Unit,
    onEditInserted: (anchor: Int, pos: Int) -> Unit,
) {
    val pendingText = pending.texts[p.index]
    val deleted = p.index in pending.deletes
    val shown = if (pendingText == null) p
    else p.copy(runs = listOf((p.runs.firstOrNull() ?: DocRun("")).copy(text = pendingText)))
    if (shown.isBlank) { Spacer(Modifier.height(8.dp)); return }

    val type = MaterialTheme.typography
    val style = when (shown.heading) {
        0 -> type.bodyMedium
        1 -> type.headlineMedium
        2 -> type.headlineSmall
        3 -> type.titleLarge
        else -> type.titleMedium
    }
    val tappable = canEdit && p.editable && p.images.isEmpty()
    var mod: Modifier = Modifier
    if (deleted) mod = mod.alpha(0.45f).background(MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.4f))
    else if (pendingText != null) mod = mod.background(MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f))
    if (tappable) mod = mod.clickable { onEdit(p) }
    Column {
        Column(mod.padding(start = (shown.indentLevel * 16).dp)) {
            if (shown.runs.isNotEmpty()) {
                val text = buildAnnotatedString {
                    if (shown.listItem) append("•  ")
                    for (r in shown.runs) withStyle(r.spanStyle(shown.heading)) { append(r.text) }
                }
                Text(text, style = style, textAlign = shown.align.toTextAlign(), modifier = Modifier.fillMaxWidth())
            }
            shown.images.forEach { bytes ->
                AsyncImage(
                    model = bytes,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxWidth().heightIn(max = 480.dp).padding(vertical = 4.dp),
                )
            }
        }
        pending.inserts[p.index]?.forEachIndexed { i, text ->
            Text(
                text,
                style = type.bodyMedium,
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
                    .background(MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.5f))
                    .clickable { onEditInserted(p.index, i) }
                    .padding(6.dp),
            )
        }
    }
}

@Composable
private fun TableView(
    t: DocBlock.Table,
    canEdit: Boolean,
    pending: DocPending,
    onEdit: (DocParagraph) -> Unit,
    onEditInserted: (anchor: Int, pos: Int) -> Unit,
) {
    val line = MaterialTheme.colorScheme.outlineVariant
    Column(Modifier.fillMaxWidth().border(1.dp, line)) {
        for (row in t.rows) {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                for (cell in row) {
                    Column(Modifier.weight(1f).fillMaxHeight().border(0.5.dp, line).padding(6.dp)) {
                        cell.forEach { ParagraphView(it, canEdit, pending, onEdit, onEditInserted) }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- XLSX

private val RowHeader = 48.dp
private val CellWidth = 112.dp
private val CellHeight = 36.dp

private data class CellTarget(val key: CellKey, val original: String)

private fun formulaError(text: String, sheetNames: List<String>): String? =
    try { FormulaEngine.normalize(text, sheetNames); null } catch (e: FormulaEngine.Invalid) { e.message ?: "Invalid formula" }

@Composable
private fun XlsxView(file: File, wb: XlsxWorkbook, session: OfficeSession, canEdit: Boolean, onMessage: (String) -> Unit) {
    var selected by rememberSaveable { mutableIntStateOf(0) }
    val pending = remember { mutableStateMapOf<CellKey, String>() }
    var editing by remember { mutableStateOf<CellTarget?>(null) }
    var extraRows by remember(selected) { mutableIntStateOf(0) }
    var extraCols by remember(selected) { mutableIntStateOf(0) }

    LaunchedEffect(pending.size) { session.dirty = pending.isNotEmpty() }
    DisposableEffect(pending) {
        session.saver = {
            val edits = pending.toMap()
            withContext(Dispatchers.IO) { saveXlsx(file, wb, edits) }
            pending.clear()
        }
        onDispose { session.saver = null }
    }

    val data by produceState<Result<SheetData>?>(null, wb, selected) {
        value = null
        value = withContext(Dispatchers.Default) { runCatching { wb.sheet(selected) } }
    }
    Column(Modifier.fillMaxSize()) {
        SheetTabs(wb.sheets.map { it.name }, selected) { selected = it }
        if (canEdit) Row(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            HintBanner("Tap a cell to edit. Start with = for a formula.", Modifier.weight(1f))
            TextButton(onClick = { extraRows += 5 }) { Text("+ Rows") }
            TextButton(onClick = { extraCols += 3 }) { Text("+ Cols") }
        }
        val d = data
        when {
            d == null -> Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
            d.isFailure -> Box(Modifier.fillMaxSize().padding(24.dp), Alignment.Center) {
                Text("Couldn't read this sheet: ${d.exceptionOrNull()?.message}")
            }
            else -> {
                val sheet = d.getOrThrow()
                SheetGrid(
                    sheet = sheet, sheetIndex = selected, canEdit = canEdit, pending = pending,
                    extraRows = extraRows, extraCols = extraCols,
                    preview = { key, text -> previewCell(key, text, wb.sheets.map { it.name }, { wb.cached(it) }, pending) },
                ) { row, col, display ->
                    val f = sheet.formulaText(row, col)
                    if (f != null && f.isEmpty()) onMessage("This is a shared or array formula, which can't be edited yet.")
                    else editing = CellTarget(CellKey(selected, row, col), if (f != null) "=$f" else display)
                }
            }
        }
    }

    editing?.let { t ->
        EditTextDialog(
            title = "Edit ${columnName(t.key.col)}${t.key.row}",
            initial = pending[t.key] ?: t.original,
            multiline = false,
            onDismiss = { editing = null },
            onConfirm = { text ->
                val bad = if (text.trim().startsWith("=")) formulaError(text, wb.sheets.map { it.name }) else null
                when {
                    bad != null -> onMessage("$bad. Supported: ${FormulaEngine.SUPPORTED}")
                    text.length > 32_767 -> onMessage("Excel cells hold at most 32,767 characters.")
                    else -> {
                        if (text == t.original) pending.remove(t.key) else pending[t.key] = text
                        editing = null
                    }
                }
            },
        )
    }
}

@Composable
private fun OdsView(wb: OdsWorkbook) {
    var selected by rememberSaveable { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize()) {
        SheetTabs(wb.names, selected) { selected = it }
        wb.sheets.getOrNull(selected)?.let { sheet ->
            SheetGrid(sheet, selected, canEdit = false, pending = emptyMap(), extraRows = 0, extraCols = 0, preview = { _, t -> t }) { _, _, _ -> }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SheetGrid(
    sheet: SheetData,
    sheetIndex: Int,
    canEdit: Boolean,
    pending: Map<CellKey, String>,
    extraRows: Int,
    extraCols: Int,
    preview: (CellKey, String) -> String,
    onCellClick: (row: Int, col: Int, display: String) -> Unit,
) {
    // When editable, show a few blank rows/columns so empty cells can be filled in.
    val totalRows = ((if (canEdit) maxOf(sheet.rows.size, 12) else sheet.rows.size) + extraRows).coerceAtMost(10_000)
    val totalCols = ((if (canEdit) maxOf(sheet.colCount, 6) else sheet.colCount) + extraCols).coerceAtMost(200)
    if (totalRows == 0 || totalCols == 0) {
        Box(Modifier.fillMaxSize(), Alignment.Center) { Text("This sheet is empty.") }
        return
    }
    Box(Modifier.fillMaxSize().horizontalScroll(rememberScrollState())) {
        LazyColumn(Modifier.fillMaxSize()) {
            stickyHeader {
                Row {
                    GridCell("", RowHeader, header = true)
                    for (c in 0 until totalCols) GridCell(columnName(c), CellWidth, header = true)
                }
            }
            items(totalRows) { i ->
                val r = i + 1
                val row = sheet.rows.getOrNull(i)
                Row {
                    GridCell("$r", RowHeader, header = true)
                    for (c in 0 until totalCols) {
                        val original = row?.getOrNull(c).orEmpty()
                        val key = CellKey(sheetIndex, r, c)
                        val staged = pending[key]
                        GridCell(
                            text = if (staged != null) preview(key, staged) else original,
                            width = CellWidth,
                            edited = staged != null,
                            onClick = if (canEdit) ({ onCellClick(r, c, original) }) else null,
                        )
                    }
                }
            }
            if (sheet.truncated) item {
                Text("Preview limited to 10,000 rows and 200 columns.", Modifier.padding(12.dp), style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun GridCell(
    text: String,
    width: Dp,
    header: Boolean = false,
    edited: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val numeric = !header && text.isNotEmpty() && text.toDoubleOrNull() != null
    var mod: Modifier = Modifier
        .width(width)
        .height(CellHeight)
        .background(if (header) scheme.surfaceVariant else if (edited) scheme.primaryContainer else scheme.surface)
        .border(0.5.dp, scheme.outlineVariant)
    if (onClick != null) mod = mod.clickable(onClick = onClick)
    Box(
        mod.padding(horizontal = 6.dp),
        contentAlignment = if (header) Alignment.Center else if (numeric) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Text(
            text, maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = if (header) FontWeight.Medium else null,
        )
    }
}

// ---------------------------------------------------------------- PPTX / ODP

private data class SlideEdit(val key: ParaKey, val initial: String)

private fun originalText(deck: PptxDocument, key: ParaKey): String? {
    val s = deck.slides.firstOrNull { it.index == key.slide } ?: return null
    return if (key.para == s.titleIndex) s.title else s.body.firstOrNull { it.index == key.para }?.text
}

@Composable
private fun EditableText(
    text: String, tappable: Boolean, edited: Boolean, style: TextStyle, weight: FontWeight?, modifier: Modifier, onClick: () -> Unit,
) {
    var m = modifier.fillMaxWidth()
    if (edited) m = m.background(MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f))
    if (tappable) m = m.clickable(onClick = onClick)
    Text(text, style = style, fontWeight = weight, modifier = m)
}

/** Slide cards. PowerPoint (.pptx) text is editable; OpenDocument presentations are view-only. */
@Composable
private fun PptxView(file: File, deck: PptxDocument, session: OfficeSession, canEdit: Boolean, isOdp: Boolean) {
    val pending = remember { mutableStateMapOf<ParaKey, String>() }
    var editing by remember { mutableStateOf<SlideEdit?>(null) }

    LaunchedEffect(pending.size) { session.dirty = pending.isNotEmpty() }
    DisposableEffect(pending) {
        session.saver = {
            val edits = pending.toMap()
            withContext(Dispatchers.IO) { if (isOdp) saveOdf(file, edits.mapKeys { it.key.para }) else savePptx(file, deck, edits) }
            pending.clear()
        }
        onDispose { session.saver = null }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (canEdit) item {
            HintBanner("Tap slide text to edit it. It keeps the paragraph's formatting. Text with links or fields is read-only.")
        }
        items(deck.slides) { s ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text("Slide ${s.index}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.outline)
                    s.title?.let { t ->
                        val key = ParaKey(s.index, s.titleIndex)
                        val shown = pending[key] ?: t
                        EditableText(
                            shown, canEdit && s.titleEditable, pending[key] != null, MaterialTheme.typography.headlineSmall, FontWeight.Bold,
                            Modifier.padding(vertical = 4.dp),
                        ) { editing = SlideEdit(key, shown) }
                    }
                    for (para in s.body) {
                        val key = ParaKey(s.index, para.index)
                        val shown = pending[key] ?: para.text
                        EditableText(
                            (if (para.bullet) "•  " else "") + shown, canEdit && para.editable, pending[key] != null,
                            MaterialTheme.typography.bodyMedium, null, Modifier.padding(start = (para.level * 16).dp, top = 4.dp),
                        ) { editing = SlideEdit(key, shown) }
                    }
                    s.images.forEach { bytes ->
                        AsyncImage(
                            model = bytes, contentDescription = null, contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp).padding(top = 8.dp),
                        )
                    }
                }
            }
        }
        if (deck.truncated) item { Text("Preview limited to the first 300 slides.", style = MaterialTheme.typography.labelMedium) }
    }

    editing?.let { e ->
        EditTextDialog(
            title = "Edit slide text",
            initial = e.initial,
            multiline = true,
            onDismiss = { editing = null },
            onConfirm = { text ->
                if (text == originalText(deck, e.key)) pending.remove(e.key) else pending[e.key] = text
                editing = null
            },
        )
    }
}
