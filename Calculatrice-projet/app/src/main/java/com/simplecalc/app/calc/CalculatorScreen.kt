package com.simplecalc.app.calc

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun CalculatorScreen(s: CalcState, onCode: (String) -> Unit) {
    val land = LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    val cs = MaterialTheme.colorScheme
    Column(
        Modifier
            .fillMaxSize()
            .background(cs.background)
            .padding(horizontal = 8.dp, vertical = 8.dp)
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .weight(if (land) 0.8f else 1f)
                .padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.Bottom,
            horizontalAlignment = Alignment.End
        ) {
            Text(
                CalcState.display(s.history), color = cs.onSurfaceVariant, fontSize = 18.sp,
                maxLines = 1, textAlign = TextAlign.End, modifier = Modifier.fillMaxWidth()
            )
            val main = if (s.error) "Erreur" else CalcState.display(s.expr).ifEmpty { "0" }
            val size = when {
                main.length > 24 -> 26.sp
                main.length > 14 -> 38.sp
                else -> if (land) 44.sp else 56.sp
            }
            Text(
                main, color = cs.onBackground, fontSize = size, maxLines = 3,
                textAlign = TextAlign.End, modifier = Modifier.fillMaxWidth()
            )
            Text(
                CalcState.display(s.preview), color = cs.onSurfaceVariant, fontSize = 24.sp,
                maxLines = 1, textAlign = TextAlign.End, modifier = Modifier.fillMaxWidth()
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                IconButton(onClick = { s.backspace() }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Effacer", tint = cs.onSurfaceVariant)
                }
            }
        }
        Column(Modifier.fillMaxWidth().weight(if (land) 1.6f else 2f)) {
            Row(Modifier.fillMaxWidth().weight(1f)) {
                Key("AC", 1) { s.clear() }
                Key("( )", 1) { s.paren() }
                Key("%", 1) { s.percent() }
                Key("÷", 3) { s.op('÷') }
            }
            Row(Modifier.fillMaxWidth().weight(1f)) {
                Key("7", 0) { s.digit('7') }; Key("8", 0) { s.digit('8') }; Key("9", 0) { s.digit('9') }
                Key("×", 3) { s.op('×') }
            }
            Row(Modifier.fillMaxWidth().weight(1f)) {
                Key("4", 0) { s.digit('4') }; Key("5", 0) { s.digit('5') }; Key("6", 0) { s.digit('6') }
                Key("−", 3) { s.op('-') }
            }
            Row(Modifier.fillMaxWidth().weight(1f)) {
                Key("1", 0) { s.digit('1') }; Key("2", 0) { s.digit('2') }; Key("3", 0) { s.digit('3') }
                Key("+", 3) { s.op('+') }
            }
            Row(Modifier.fillMaxWidth().weight(1f)) {
                Key("±", 0) { s.toggleSign() }
                Key("0", 0) { s.digit('0') }
                Key(if (CalcState.display("0.5").contains(',')) "," else ".", 0) { s.dot() }
                Key("=", 2) { s.calculate()?.let(onCode) }
            }
        }
    }
}

@Composable
private fun RowScope.Key(label: String, kind: Int, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val bg = when (kind) {
        1 -> cs.secondaryContainer
        2 -> cs.primary
        3 -> cs.tertiaryContainer
        else -> cs.surfaceVariant
    }
    val fg = when (kind) {
        1 -> cs.onSecondaryContainer
        2 -> cs.onPrimary
        3 -> cs.onTertiaryContainer
        else -> cs.onSurfaceVariant
    }
    Box(
        Modifier
            .weight(1f)
            .fillMaxHeight()
            .padding(4.dp)
            .clip(RoundedCornerShape(28.dp))
            .background(bg)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = fg, fontSize = 26.sp)
    }
}
