package smartsync

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun WorkspaceHeader(member: String?, personal: Boolean, project: TeamProject?, mounts: List<ProjectMount>,
    enabled: Boolean, switchTo: (TeamProject) -> Unit, twoFactor: () -> Unit, logout: () -> Unit, onExit: () -> Unit) {
    var projectMenu by remember { mutableStateOf(false) }
    var accountMenu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().height(64.dp).background(Chrome).padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(13.dp)) {
        BrandMark()
        Text("SmartSync AI", color = Ink, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        if (project != null) {
            Box {
                OutlinedButton(onClick = { projectMenu = true }, enabled = enabled,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
                    Text(project.name, Modifier.widthIn(max = 240.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.width(8.dp))
                    Text("⌄", color = Muted)
                }
                DropdownMenu(projectMenu, { projectMenu = false }) {
                    for (mount in mounts) DropdownMenuItem(
                        text = { Text(mount.project.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        onClick = { projectMenu = false; switchTo(mount.project) },
                        trailingIcon = { if (mount.project.id == project.id) Text("✓", color = Violet) })
                }
            }
        }
        Spacer(Modifier.weight(1f))
        if (member != null) Box {
            TextButton(onClick = { accountMenu = true }, enabled = enabled) {
                Box(Modifier.size(26.dp).background(Lavender, CardShape), contentAlignment = Alignment.Center) {
                    Text(member.take(1).uppercase(), color = Violet, fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.width(7.dp))
                Text(member, Modifier.widthIn(max = 120.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.width(6.dp))
                Text("⌄", color = Muted)
            }
            DropdownMenu(accountMenu, { accountMenu = false }) {
                if (personal) {
                    DropdownMenuItem({ Text("Autentificare în doi pași") }, { accountMenu = false; twoFactor() })
                    DropdownMenuItem({ Text("Ieși din cont") }, { accountMenu = false; logout() })
                    HorizontalDivider()
                }
                DropdownMenuItem({ Text("Închide complet") }, { accountMenu = false; onExit() })
            }
        }
    }
}

@Composable
private fun BrandMark() {
    Box(Modifier.size(32.dp).background(Brush.linearGradient(listOf(Color(0xFF997DFF), Color(0xFF654BCB))), CardShape),
        contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(20.dp)) {
            val unit = size.width / 24f
            val cloud = androidx.compose.ui.graphics.Path().apply {
                moveTo(5.5f * unit, 18 * unit)
                cubicTo(0.3f * unit, 18 * unit, -0.4f * unit, 10 * unit, 4.5f * unit, 9.2f * unit)
                cubicTo(6.6f * unit, 2 * unit, 16.6f * unit, 2.8f * unit, 18 * unit, 10 * unit)
                cubicTo(23 * unit, 9.2f * unit, 25 * unit, 18 * unit, 16.5f * unit, 18 * unit)
            }
            val stroke = 1.8f * unit
            drawPath(cloud, Color.White, style = Stroke(stroke, cap = StrokeCap.Round))
            drawLine(Color.White, Offset(11 * unit, 21 * unit), Offset(11 * unit, 10 * unit), stroke, StrokeCap.Round)
            drawLine(Color.White, Offset(7.5f * unit, 13.5f * unit), Offset(11 * unit, 10 * unit), stroke, StrokeCap.Round)
            drawLine(Color.White, Offset(14.5f * unit, 13.5f * unit), Offset(11 * unit, 10 * unit), stroke, StrokeCap.Round)
        }
    }
}
