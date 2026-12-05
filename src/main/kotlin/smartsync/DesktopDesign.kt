package smartsync

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.file.Path
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal val Background = Color(0xFF0E131B)
internal val Chrome = Color(0xFF10151E)
internal val Panel = Color(0xFF171D29)
internal val Border = Color(0xFF2A3345)
internal val Ink = Color(0xFFEDF1F9)
internal val Muted = Color(0xFFA0ADC3)
internal val Violet = Color(0xFFAD9CFF)
private val Primary = Color(0xFF694FDA)
internal val Lavender = Color(0xFF2D2549)
internal val Green = Color(0xFF74E0B7)
internal val GreenFill = Color(0xFF193631)
internal val Amber = Color(0xFFF2C483)
internal val AmberFill = Color(0xFF3A3025)
private val Red = Color(0xFFFFA6B6)
private val RedFill = Color(0xFF402A36)
private val Blue = Color(0xFF8EC6FF)
private val BlueFill = Color(0xFF20314A)
internal val CardShape = RoundedCornerShape(12.dp)
private val SmallShape = RoundedCornerShape(8.dp)
internal val displayDate = DateTimeFormatter.ofPattern("dd.MM.yyyy, HH:mm").withZone(ZoneId.systemDefault())
private val displayTime = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault())

internal val smartSyncColors = darkColorScheme(
    primary = Primary, onPrimary = Color.White, secondary = Violet, onSecondary = Background,
    secondaryContainer = Lavender, onSecondaryContainer = Ink, surface = Panel,
    surfaceContainer = Panel, surfaceContainerHigh = Panel, background = Background, onBackground = Ink,
    onSurface = Ink, onSurfaceVariant = Muted, outline = Border, error = Red, errorContainer = RedFill
)

internal val smartSyncTypography = Typography().let { base ->
    base.copy(
        bodyLarge = base.bodyLarge.copy(fontSize = 14.sp),
        bodyMedium = base.bodyMedium.copy(fontSize = 13.sp),
        bodySmall = base.bodySmall.copy(fontSize = 12.sp),
        labelLarge = base.labelLarge.copy(fontSize = 12.sp),
        labelMedium = base.labelMedium.copy(fontSize = 11.sp)
    )
}

@Composable
internal fun Sidebar(page: Page, modifier: Modifier, allowWorkspacePages: Boolean, review: Boolean, deliver: Boolean, invitations: Int,
    onPage: (Page) -> Unit) {
    Column(modifier.fillMaxHeight().background(Chrome).padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        NavItem("Proiecte", Page.SHARED.icon, page == Page.SHARED, invitations.takeIf { it > 0 }) { onPage(Page.SHARED) }
        NavItem("Setări", Page.SETTINGS.icon, page == Page.SETTINGS) { onPage(Page.SETTINGS) }
        if (deliver) NavItem(Page.DELIVERY.label, Page.DELIVERY.icon, page == Page.DELIVERY) { onPage(Page.DELIVERY) }
        if (allowWorkspacePages) {
            HorizontalDivider(Modifier.padding(horizontal = 6.dp, vertical = 6.dp), color = Border)
            NavItem("Sincronizare", Page.SYNC.icon, page == Page.SYNC) { onPage(Page.SYNC) }
            NavItem("Fișiere", Page.FILES.icon, page == Page.FILES) { onPage(Page.FILES) }
            NavItem("Participanți", Page.MEMBERS.icon, page == Page.MEMBERS) { onPage(Page.MEMBERS) }
            NavItem("Decizii AI", Page.MERGES.icon, page == Page.MERGES) { onPage(Page.MERGES) }
            NavItem("Istoric", Page.HISTORY.icon, page == Page.HISTORY) { onPage(Page.HISTORY) }
            if (review) NavItem("Modificări", Page.REVIEW.icon, page == Page.REVIEW) { onPage(Page.REVIEW) }
        }
    }
}

@Composable
private fun RailLabel(value: String) {
    Text(value, Modifier.padding(start = 11.dp, top = 9.dp, bottom = 4.dp),
        color = Muted, fontSize = 11.sp, fontWeight = FontWeight.Medium)
}

@Composable
private fun NavItem(label: String, icon: String, active: Boolean, badge: Int? = null, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = SmallShape,
        color = if (active) Lavender else Color.Transparent, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.height(40.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(3.dp).height(24.dp).background(if (active) Violet else Color.Transparent, SmallShape))
            Text(icon, Modifier.padding(start = 8.dp).width(26.dp), color = if (active) Violet else Muted, fontSize = 17.sp)
            Text(label, Modifier.weight(1f), color = if (active) Ink else Muted, fontSize = 12.sp,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (badge != null) {
                Tag(badge.toString(), Color.White, Primary)
                Spacer(Modifier.width(7.dp))
            }
        }
    }
}

@Composable
internal fun PageHeading(page: Page, project: String, query: String, directory: String) {
    val title = when {
        query.isNotBlank() -> "Rezultatele căutării"
        page == Page.HOME -> project
        else -> page.label
    }
    val description = when {
        query.isNotBlank() -> "Fișiere și foldere care conțin „${query.trim()}”."
        page == Page.HOME -> "Situația fișierelor și versiunilor din proiectul local."
        page == Page.FILES -> directory.ifEmpty { "Explorează fișierele și folderele proiectului." }
        page == Page.SHARED -> "Accesul la proiecte și colaborarea cu membrii echipei."
        page == Page.SYNC -> "Aprobă, publică și preia versiunile proiectului."
        page == Page.HISTORY -> "Compară și restaurează versiunile salvate."
        page == Page.REVIEW -> "Verifică diferențele înainte de a le salva în istoric."
        page == Page.ASSISTANT -> "Pune întrebări despre proiect și fișierele sale."
        else -> "Preferințe pentru proiectul local."
    }
    Column(Modifier.padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(if (page == Page.HOME) "Spațiul meu  ›  Prezentare generală" else "$project  ›  ${page.label}",
            color = Muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(title, fontSize = 28.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.6).sp,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(description, color = Muted, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun SummaryCards(state: WorkspaceState, revisions: Int, onShow: (Page, FileFilter) -> Unit) {
    val indexed = state.files.size - state.pending.count { it.kind != "Șters" }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        SummaryCard("✓", "Fișiere aprobate", "$indexed / ${state.files.size}", "Starea proiectului local",
            Green, Modifier.weight(1f)) { onShow(Page.FILES, FileFilter.ALL) }
        SummaryCard("◇", "Modificări locale", state.pending.size.toString(),
            if (state.pending.isEmpty()) "Nicio modificare în așteptare" else "În așteptarea aprobării",
            Amber, Modifier.weight(1f)) { onShow(Page.FILES, FileFilter.CHANGES) }
        SummaryCard("◷", "Versiuni salvate", revisions.toString(), "În istoricul local",
            Violet, Modifier.weight(1f)) { onShow(Page.HISTORY, FileFilter.ALL) }
    }
}

@Composable
private fun SummaryCard(icon: String, label: String, count: String, detail: String, tint: Color,
    modifier: Modifier, onClick: () -> Unit) {
    Surface(onClick = onClick, modifier = modifier.height(95.dp), shape = CardShape, color = Panel,
        border = BorderStroke(1.dp, Border)) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(icon, color = tint, fontSize = 15.sp)
                Text(label, color = Muted, fontSize = 11.sp, maxLines = 2, lineHeight = 13.sp)
            }
            Text(count, fontSize = 21.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(detail, color = Muted, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

internal fun visibleRows(state: WorkspaceState, directory: String, query: String,
    filter: FileFilter, descending: Boolean): List<FileRow> {
    val search = query.trim()
    val pending = state.pending.associateBy(Change::path)
    val files = state.files.associateBy(Entry::path)
    val rows = if (filter == FileFilter.ALL) {
        state.directories.map { FileRow(it, folder = true) } +
            state.files.map { FileRow(it.path, it, pending[it.path]?.kind) }
    } else state.pending.filter { filter.kind == null || filter.kind == it.kind }
        .map { FileRow(it.path, files[it.path], it.kind) }
    val result = rows.filter {
        when {
            search.isNotEmpty() -> it.path.contains(search, ignoreCase = true)
            filter != FileFilter.ALL -> directory.isEmpty() || it.path.startsWith("$directory/")
            else -> it.path.substringBeforeLast('/', "") == directory
        }
    }
    val order = compareBy<FileRow, String>(String.CASE_INSENSITIVE_ORDER) { it.path }
    return result.sortedWith(compareBy<FileRow> { !it.folder }.then(if (descending) order.reversed() else order))
}

@Composable
internal fun FileFilters(filter: FileFilter, directory: String, descending: Boolean, onFilter: (FileFilter) -> Unit,
    onParent: () -> Unit, onSort: () -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (directory.isNotEmpty()) TextButton(onClick = onParent) { Text("↑ Părinte", color = Violet) }
        FileFilter.entries.forEach {
            FilterChip(selected = filter == it, onClick = { onFilter(it) }, label = { Text(it.label) })
        }
        TextButton(onClick = onSort) { Text(if (descending) "Z–A" else "A–Z", color = Violet) }
    }
    Spacer(Modifier.height(5.dp))
}

@Composable
internal fun FileTable(rows: List<FileRow>, active: FileRow?, modifier: Modifier, dashboard: Boolean, canReview: Boolean,
    onReview: () -> Unit, locks: Map<String, TeamLock> = emptyMap(), member: String? = null,
    onActivate: (FileRow) -> Unit) {
    Surface(modifier.fillMaxWidth(), shape = CardShape, border = BorderStroke(1.dp, Border), color = Panel) {
        Column {
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(if (dashboard) "Fișiere și foldere" else "Fișiere", fontWeight = FontWeight.Bold)
                    Text("${rows.size} elemente", color = Muted, fontSize = 11.sp)
                }
                if (canReview) TextButton(onClick = onReview) {
                    Text("Vezi modificările", color = if (canReview) Violet else Muted)
                }
            }
            HorizontalDivider(color = Border)
            Row(Modifier.fillMaxWidth().background(Chrome).padding(horizontal = 14.dp, vertical = 8.dp)) {
                ColumnLabel("Nume", Modifier.weight(1f))
                ColumnLabel("Tip", Modifier.width(70.dp))
                ColumnLabel("Stare", Modifier.width(96.dp))
                ColumnLabel("Dimensiune", Modifier.width(72.dp))
            }
            if (rows.isEmpty()) Box(Modifier.weight(1f).fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                Text("Nu există elemente de afișat.", color = Muted)
            } else LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                items(rows, key = { if (it.folder) "folder/${it.path}" else "file/${it.path}" }) { row ->
                    Surface(onClick = { onActivate(row) }, modifier = Modifier.fillMaxWidth(),
                        color = if (!row.folder && row.path == active?.path) Lavender else Panel) {
                        Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Row(Modifier.weight(1f).padding(end = 7.dp), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                                Box(Modifier.size(26.dp).background(if (row.folder) Lavender else BlueFill, SmallShape),
                                    contentAlignment = Alignment.Center) {
                                    Text(if (row.folder) "▣" else "▤", color = if (row.folder) Violet else Blue, fontSize = 14.sp)
                                }
                                Column(Modifier.weight(1f)) {
                                    Text(row.path.substringAfterLast('/'), fontWeight = FontWeight.SemiBold,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    if ('/' in row.path) Text(row.path.substringBeforeLast('/'), color = Muted, fontSize = 10.sp,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            Text(if (row.folder) "Folder" else row.path.substringAfterLast('/').substringAfterLast('.', "Fișier").uppercase(),
                                Modifier.width(70.dp).padding(end = 4.dp), color = Muted, fontSize = 11.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Box(Modifier.width(96.dp)) {
                                if (!row.folder) {
                                    val hold = locks[row.path]
                                    when {
                                        hold == null -> FileStatus(row.change)
                                        hold.owner == member -> Tag("Rezervat de tine", Green, GreenFill)
                                        else -> Tag("Rezervat", Amber, AmberFill)
                                    }
                                }
                            }
                            Text(row.file?.bytes?.let(::formatBytes) ?: "—", Modifier.width(72.dp), color = Muted,
                                fontSize = 11.sp, maxLines = 1)
                        }
                    }
                    HorizontalDivider(color = Border)
                }
            }
        }
    }
}

@Composable
private fun ColumnLabel(text: String, modifier: Modifier) {
    Text(text, modifier, color = Muted, fontSize = 10.sp, fontWeight = FontWeight.Bold, maxLines = 1)
}

@Composable
private fun FileStatus(change: String?) {
    when (change) {
        "Nou" -> Tag("Nou", Blue, BlueFill)
        "Modificat" -> Tag("Modificat", Amber, AmberFill)
        "Șters" -> Tag("Șters", Red, RedFill)
        else -> Tag("✓ Aprobat", Green, GreenFill)
    }
}

@Composable
private fun Tag(text: String, ink: Color, fill: Color) {
    Text(text, Modifier.background(fill, RoundedCornerShape(6.dp)).padding(horizontal = 7.dp, vertical = 3.dp),
        color = ink, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
}

@Composable
internal fun FileDetails(root: Path, row: FileRow, modifier: Modifier, copy: (String) -> Unit, compact: Boolean = false) {
    val preview by produceState(Preview("Se încarcă…"), root, row) {
        value = Preview("Se încarcă…")
        value = if (row.file == null) Preview("Fișierul nu mai este disponibil local.")
            else withContext(Dispatchers.IO) { readPreview(root, row.path) }
    }
    Surface(modifier, shape = CardShape, border = BorderStroke(1.dp, Border), color = Panel) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp)) {
            if (!compact) Text(row.path, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (compact) Text(row.path, Modifier.weight(1f), fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("Copiază calea", Modifier.clickable { copy(row.path) }.padding(vertical = 4.dp), color = Violet, fontSize = 11.sp)
                row.file?.let {
                    Text("SHA-256", Modifier.clickable { copy(it.sha) }.padding(vertical = 4.dp), color = Violet, fontSize = 11.sp)
                }
            }
            if (preview.truncated) Text("Primele 12 KiB", color = Muted, fontSize = 10.sp)
            Spacer(Modifier.height(4.dp))
            Box(Modifier.fillMaxWidth().weight(1f).background(Background, SmallShape)
                .verticalScroll(rememberScrollState()).padding(8.dp)) {
                SelectionContainer {
                    Text(preview.text, color = if (preview.available) Ink else Muted,
                        fontFamily = if (preview.available) FontFamily.Monospace else FontFamily.Default,
                        fontSize = 11.sp, lineHeight = 16.sp)
                }
            }
        }
    }
}

@Composable
internal fun ContextRail(state: WorkspaceState?, active: FileRow?, history: List<Revision>, copy: (String) -> Unit,
    onAssistant: (String) -> Unit, onHistory: () -> Unit, modifier: Modifier) {
    LazyColumn(modifier.fillMaxHeight().padding(horizontal = 13.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            var lookup by remember(state?.root) { mutableStateOf("") }
            Column(Modifier.fillMaxWidth().background(
                Brush.linearGradient(listOf(Lavender, Panel)), CardShape).border(1.dp, Border, CardShape).padding(13.dp)) {
                Text("✦  Asistent SmartSync", color = Ink, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Text("Pune o întrebare despre fișierul selectat.", color = Muted, fontSize = 12.sp)
                if (state != null) OutlinedTextField(lookup, { lookup = it }, Modifier.fillMaxWidth(),
                    singleLine = true, placeholder = { Text("Întrebarea ta…", fontSize = 11.sp) },
                    trailingIcon = { TextButton(onClick = { onAssistant(lookup) }) { Text("Scrie", color = Violet) } })
                else TextButton(onClick = { onAssistant("") }) { Text("Deschide asistentul", color = Violet) }
            }
        }
        if (state != null && active != null) item(key = "preview") {
            key(state.root, active.path) {
                FileDetails(state.root, active, Modifier.fillMaxWidth().height(178.dp), copy)
            }
        }
        item {
            Surface(Modifier.fillMaxWidth(), color = Panel, shape = CardShape, border = BorderStroke(1.dp, Border)) {
                Column(Modifier.padding(horizontal = 13.dp, vertical = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Activitate recentă", Modifier.weight(1f), fontWeight = FontWeight.Bold)
                        if (state != null && history.isNotEmpty()) TextButton(onClick = onHistory) {
                            Text("Vezi tot", color = Violet)
                        }
                    }
                    if (history.isEmpty()) Text("Nicio aprobare salvată.", Modifier.padding(vertical = 6.dp), color = Muted, fontSize = 12.sp)
                    history.take(3).forEach { revision ->
                        Row(Modifier.padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("◦", color = Violet, fontSize = 19.sp)
                            Column {
                                Text("Versiunea ${revision.id} · ${revision.files.size} fișiere", fontSize = 12.sp)
                                Text(displayDate.format(Instant.ofEpochMilli(revision.time)), color = Muted, fontSize = 10.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ReviewShortcut(count: Int, idle: Boolean, onReview: () -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = CardShape, color = Panel, border = BorderStroke(1.dp, Border)) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("✦", color = Violet, fontSize = 18.sp)
            Column(Modifier.weight(1f)) {
                Text("Revizuirea modificărilor", fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                Text("$count în așteptarea aprobării", color = Muted, fontSize = 11.sp)
            }
            TextButton(onClick = onReview, enabled = idle) { Text("Vezi modificările", color = if (idle) Violet else Muted) }
        }
    }
}

@Composable
internal fun StatusBar(state: WorkspaceState?, scannedAt: Instant?, busy: Boolean, member: String?) {
    HorizontalDivider(color = Border)
    Row(Modifier.fillMaxWidth().height(35.dp).background(Chrome).padding(horizontal = 19.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        Text(if (busy) "●  Operație în curs" else "●  Spațiu de lucru local", color = if (busy) Amber else Green,
            fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        if (state != null) Text("${state.files.size} fișiere  ·  ${state.pending.size} modificări", color = Muted, fontSize = 11.sp)
        Spacer(Modifier.weight(1f))
        scannedAt?.let { Text("Ultima scanare: ${displayTime.format(it)}", color = Muted, fontSize = 11.sp) }
        Text(member?.let { "Conectat · $it" } ?: "Server neconectat", color = Muted, fontSize = 11.sp)
    }
}

@Composable
internal fun SecondaryAction(label: String, enabled: Boolean, action: () -> Unit) {
    OutlinedButton(onClick = action, enabled = enabled, shape = SmallShape) { Text(label, color = if (enabled) Ink else Muted) }
}

@Composable
internal fun EmptyPanel(title: String, description: String, icon: String, actionLabel: String? = null,
    enabled: Boolean = true, action: () -> Unit = {}) {
    Surface(Modifier.fillMaxSize(), shape = CardShape, color = Panel, border = BorderStroke(1.dp, Border)) {
        Box(Modifier.fillMaxSize().padding(20.dp), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.size(46.dp).background(Lavender, CircleShape), contentAlignment = Alignment.Center) {
                    Text(icon, color = Violet, fontSize = 22.sp)
                }
                Text(title, style = MaterialTheme.typography.titleLarge)
                Text(description, color = Muted)
                if (actionLabel != null) Button(onClick = action, enabled = enabled) { Text(actionLabel) }
            }
        }
    }
}

@Composable
internal fun SyncPage(state: WorkspaceState, busy: Boolean, scannedAt: Instant?, onReview: () -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = CardShape, color = Panel, border = BorderStroke(1.dp, Border)) {
        Column(Modifier.padding(17.dp), verticalArrangement = Arrangement.spacedBy(11.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Urmărire automată a fișierelor", fontWeight = FontWeight.Bold)
            }
            Text(scannedAt?.let { "Ultima scanare: ${displayDate.format(it)}" } ?: "Scanarea nu a pornit.", color = Muted)
            HorizontalDivider(color = Border)
            Text("${state.files.size} fișiere • ${state.directories.size} foldere • ${state.pending.size} modificări")
            Text("Nou: ${state.pending.count { it.kind == "Nou" }}   ·   Modificat: ${state.pending.count { it.kind == "Modificat" }}   ·   Șters: ${state.pending.count { it.kind == "Șters" }}",
                color = Muted)
            if (state.pending.isNotEmpty()) TextButton(enabled = !busy, onClick = onReview) { Text("Verifică modificările", color = Violet) }
        }
    }
}

@Composable
internal fun SettingsPage() {
    Surface(Modifier.fillMaxWidth(), shape = CardShape, color = Panel, border = BorderStroke(1.dp, Border)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                Text("Istoric automat", fontWeight = FontWeight.Bold)
                Text("Fișierele noi, modificate și șterse sunt înregistrate cât timp proiectul este deschis.", color = Muted)
            }
        }
    }
}

@Composable
internal fun ReviewNotice() {
    Surface(Modifier.fillMaxWidth().padding(bottom = 10.dp), shape = CardShape, color = Lavender) {
        Text("Aprobă versiunile în istoricul local înainte de publicare.", Modifier.padding(12.dp), color = Ink)
    }
}

@Composable
internal fun FolderDialog(onClose: () -> Unit, onSave: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    val valid = name.isNotBlank() && name.trim() !in listOf(".", "..") && name.none { it in "/\\:" }
    AlertDialog(onDismissRequest = onClose, title = { Text("Creează folder nou") }, text = {
        OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("Numele folderului") })
    }, confirmButton = { Button(onClick = { onSave(name.trim()) }, enabled = valid) { Text("Creează") } },
        dismissButton = { TextButton(onClick = onClose) { Text("Anulează", color = Violet) } })
}

@Composable
internal fun ErrorBanner(error: String, onClose: () -> Unit) {
    Surface(Modifier.fillMaxWidth().padding(bottom = 8.dp), color = RedFill, shape = SmallShape) {
        Row(Modifier.padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(error, Modifier.weight(1f), color = Red, fontSize = 12.sp)
            TextButton(onClick = onClose) { Text("Închide", color = Red) }
        }
    }
}
