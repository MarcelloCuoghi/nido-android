package org.opennest.nido

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp

/** Stile di Nido. Il verde manca di proposito: è ammesso solo con un adattatore L3 e tutti i controlli superati (AND-022). */
internal object NidoColors {
    val Ink = Color(0xFF14212B)
    val Muted = Color(0xFF4A5A66)
    val Mist = Color(0xFFEEF2F5)
    val Line = Color(0xFFE3E8EC)
    val Petrol = Color(0xFF1D5B79)
    val PetrolPale = Color(0xFFDCE8EF)
    val Amber = Color(0xFFFFC44D)

    /** Solo per un incidente critico. */
    val Red = Color(0xFFB3201B)
    val RedDeep = Color(0xFF8C1713)
}

@OptIn(ExperimentalTextApi::class)
private val hyperlegible = FontFamily(
    listOf(400, 600, 700).map {
        Font(
            R.font.atkinson_hyperlegible_next,
            FontWeight(it),
            variationSettings = FontVariation.Settings(FontVariation.weight(it)),
        )
    },
)

private fun style(size: Int, line: Int, weight: Int) =
    TextStyle(fontFamily = hyperlegible, fontWeight = FontWeight(weight), fontSize = size.sp, lineHeight = line.sp)

@Composable
internal fun NidoTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = lightColorScheme(
        primary = NidoColors.Ink,
        onPrimary = Color.White,
        secondaryContainer = NidoColors.PetrolPale,
        onSecondaryContainer = NidoColors.Ink,
        background = NidoColors.Mist,
        onBackground = NidoColors.Ink,
        surface = Color.White,
        onSurface = NidoColors.Ink,
        onSurfaceVariant = NidoColors.Muted,
        error = NidoColors.Red,
    ),
    typography = Typography(
        headlineLarge = style(33, 39, 700),
        headlineMedium = style(28, 33, 700),
        titleLarge = style(18, 25, 600),
        titleMedium = style(17, 23, 600),
        titleSmall = style(14, 20, 600),
        bodyLarge = style(17, 25, 400),
        bodyMedium = style(15, 21, 400),
        bodySmall = style(14, 20, 400),
        labelLarge = style(17, 24, 700),
        labelMedium = style(13, 18, 600),
    ),
    content = content,
)

/** `UNKNOWN` non è `EMPTY`: ha un segno suo, non un cuscino vuoto. */
internal enum class SeatSign { OCCUPIED, EMPTY, UNKNOWN }

private val shell = PathParser().parsePathString("M34 66V30a18 18 0 0 1 18-18h16a18 18 0 0 1 18 18v36M22 58v36a14 14 0 0 0 14 14h48a14 14 0 0 0 14-14V58").toPath()
private val question = PathParser().parsePathString("M54 40a6.5 6.5 0 1 1 9 6c-2 1-3 2.5-3 5M60 58v0.2").toPath()

/** Decorativo: lo stato è sempre scritto accanto. */
@Composable
internal fun Seat(sign: SeatSign, size: Dp, color: Color, modifier: Modifier = Modifier) = Canvas(modifier.size(size)) {
    scale(this.size.width / 120f, Offset.Zero) {
        val line = Stroke(4f, cap = StrokeCap.Round)
        drawPath(shell, color, style = line)
        drawRoundRect(
            color, Offset(30f, 74f), Size(60f, 22f), CornerRadius(11f),
            style = when (sign) {
                SeatSign.OCCUPIED -> Fill
                SeatSign.EMPTY -> line
                SeatSign.UNKNOWN -> Stroke(4f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(7f, 8f)))
            },
        )
        if (sign == SeatSign.UNKNOWN) drawPath(question, color, style = line)
    }
}
