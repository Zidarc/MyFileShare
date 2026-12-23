package com.zidarc.myfileshare.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides.Companion.Horizontal
import androidx.compose.foundation.layout.WindowInsetsSides.Companion.Top
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zidarc.myfileshare.Row as Entry
import com.zidarc.myfileshare.connected
import com.zidarc.myfileshare.core.Computer
import com.zidarc.myfileshare.core.Connection

/** What scrolls ends below the clock and the battery, not behind them. */
@Composable fun Modifier.belowStatusBar() = windowInsetsPadding(WindowInsets.safeDrawing.only(Top + Horizontal))

enum class Look { PRIMARY, PLAIN, QUIET }

@Composable fun Button(text: String, modifier: Modifier = Modifier, kind: Look = Look.PLAIN, icon: ImageVector? = null, onClick: () -> Unit) {
    val back = when (kind) { Look.PRIMARY -> look.amber; Look.PLAIN -> look.surface; Look.QUIET -> Color.Transparent }
    Surface(onClick, modifier.semantics { role = Role.Button }.defaultMinSize(minHeight = 48.dp), shape = Control, color = back, contentColor = if (kind == Look.PRIMARY) look.onAmber else look.ink, border = if (kind == Look.PLAIN) BorderStroke(1.dp, look.line) else null) {
        Row(Modifier.padding(PaddingValues(horizontal = 14.dp, vertical = 8.dp)), Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
            if (icon != null) Icon(icon, null, Modifier.size(20.dp))
            Text(text, style = Type.strong, textAlign = TextAlign.Center)
        }
    }
}

@Composable fun IconButton(icon: ImageVector, label: String, onClick: () -> Unit) =
    Surface(onClick, Modifier.semantics { role = Role.Button }.size(48.dp), shape = Control, color = Color.Transparent, contentColor = look.muted) {
        Box(contentAlignment = Alignment.Center) { Icon(icon, label, Modifier.size(24.dp)) }
    }

@Composable fun Heading(text: String, modifier: Modifier = Modifier) = Text(text, modifier.semantics { heading() }, look.ink, style = Type.title)

/** Two ends and a line. The line is the status, which is also in the sentence above it, so screen readers skip this. */
@Composable fun Line(phone: String, computer: Computer, moving: Entry?) = Row(Modifier.fillMaxWidth().clearAndSetSemantics {}, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
    val there = computer.connected
    End(Icons.phone, phone, look.ink, Modifier.weight(1f, fill = false))
    val amber = look.amber
    val grey = if (moving != null) look.line else look.muted
    Canvas(Modifier.weight(1f).height(5.dp)) {
        val y = size.height / 2
        val round = size.height / 2
        fun stroke(from: Float, to: Float, color: Color, dashes: PathEffect? = null) =
            drawLine(color, Offset(round + (size.width - 2 * round) * from, y), Offset(round + (size.width - 2 * round) * to, y), size.height, if (dashes == null) StrokeCap.Round else StrokeCap.Butt, dashes)
        when {
            moving != null -> {
                stroke(0f, 1f, grey)
                if (moving.progress > 0) if (moving.sent) stroke(0f, moving.progress, amber) else stroke(1 - moving.progress, 1f, amber)
            }
            computer.link == Connection.WIFI -> stroke(0f, 1f, amber)
            there -> stroke(0f, 1f, amber, PathEffect.dashPathEffect(floatArrayOf(10.dp.toPx(), 6.dp.toPx())))
            else -> {
                stroke(0f, .36f, grey)
                stroke(.64f, 1f, grey)
            }
        }
    }
    End(Icons.laptop, computer.name, if (there) look.ink else look.muted, Modifier.weight(1f, fill = false))
}

@Composable private fun End(icon: ImageVector, name: String, color: Color, modifier: Modifier) = Row(modifier, Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
    Icon(icon, null, Modifier.size(20.dp), color)
    Text(name, color = color, style = Type.strong, maxLines = 1, overflow = TextOverflow.Ellipsis)
}
