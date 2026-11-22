package com.techflyers.compose.file.explorer.screen.viewer.pdf.reflow

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FormatAlignCenter
import androidx.compose.material.icons.rounded.FormatAlignJustify
import androidx.compose.material.icons.rounded.FormatAlignLeft
import androidx.compose.material.icons.rounded.FormatAlignRight
import androidx.compose.material.icons.rounded.FormatLineSpacing
import androidx.compose.material.icons.rounded.FormatSize
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private enum class ReflowTab(val icon: ImageVector) {
    TEXT(Icons.Rounded.FormatSize),
    LAYOUT(Icons.Rounded.FormatLineSpacing),
    MORE(Icons.Rounded.Settings)
}

/**
 * KOReader style bottom configuration bar (see the "Font Size / Word Gap / Reflow" panel in
 * koptoptions.lua) with a tab strip at the bottom. Options that need reflow are dimmed and
 * disabled while reflow is off, exactly like KOReader's `enabled_func = text_wrap == 1`.
 *
 * Tab TEXT   : font size presets, Font Size -/+ (fine tuning), Word Gap, Reflow off/on
 * Tab LAYOUT : Line Spacing, Alignment, Typeface
 * Tab MORE   : Document Columns, Writing Direction, Render Quality, reset
 */
@Composable
fun ReflowConfigBar(
    settings: ReflowSettings,
    onChange: (ReflowSettings) -> Unit,
    onReflowToggle: (Boolean) -> Unit,
    nativeAvailable: Boolean = false,
    modifier: Modifier = Modifier
) {
    val nativeActive = nativeAvailable && settings.useNativeEngine
    var tab by rememberSaveable { mutableStateOf(ReflowTab.TEXT.ordinal) }
    val reflowOn = settings.enabled

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = 8.dp,
        shadowElevation = 12.dp
    ) {
        Column(Modifier.navigationBarsPadding()) {
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                when (ReflowTab.entries[tab]) {
                    ReflowTab.TEXT -> {
                        FontPresetRow(settings, reflowOn) { onChange(settings.copy(fontScale = it)) }
                        OptionRow("Font Size") {
                            Segmented(
                                options = listOf("decrease", "increase"), selected = -1, enabled = reflowOn
                            ) { onChange(settings.withFontDelta(if (it == 0) -ReflowSettings.FONT_STEP else ReflowSettings.FONT_STEP)) }
                        }
                        OptionRow("Word Gap") {
                            Segmented(
                                options = WordGap.entries.map { it.label },
                                selected = settings.wordGap.ordinal, enabled = reflowOn
                            ) { onChange(settings.copy(wordGap = WordGap.entries[it])) }
                        }
                        OptionRow("Reflow") {
                            Segmented(
                                options = listOf("off", "on"), selected = if (reflowOn) 1 else 0, enabled = true
                            ) { onReflowToggle(it == 1) }
                        }
                    }

                    ReflowTab.LAYOUT -> {
                        OptionRow("Line Spacing") {
                            Segmented(
                                options = listOf("small", "medium", "large"),
                                selected = ReflowSettings.LINE_SPACINGS.indexOfFirst { kotlin.math.abs(it - settings.lineSpacing) < 0.01f },
                                enabled = reflowOn
                            ) { onChange(settings.copy(lineSpacing = ReflowSettings.LINE_SPACINGS[it])) }
                        }
                        OptionRow("Alignment") {
                            SegmentedCells(
                                count = 5,
                                selected = ReflowSettings.JUSTIFICATIONS.indexOf(settings.justification),
                                enabled = reflowOn,
                                onSelect = { onChange(settings.copy(justification = ReflowSettings.JUSTIFICATIONS[it])) }
                            ) { i, tint ->
                                when (i) {
                                    0 -> CellText("auto", tint)
                                    1 -> Icon(Icons.Rounded.FormatAlignLeft, "left", tint = tint)
                                    2 -> Icon(Icons.Rounded.FormatAlignCenter, "center", tint = tint)
                                    3 -> Icon(Icons.Rounded.FormatAlignRight, "right", tint = tint)
                                    else -> Icon(Icons.Rounded.FormatAlignJustify, "justify", tint = tint)
                                }
                            }
                        }
                        if (nativeActive) {
                            OptionRow("Margin") {
                                Segmented(
                                    options = ReflowSettings.PAGE_MARGINS.map { "%.2f".format(it) },
                                    selected = ReflowSettings.PAGE_MARGINS.indexOfFirst { kotlin.math.abs(it - settings.pageMargin) < 0.001f },
                                    enabled = reflowOn
                                ) { onChange(settings.copy(pageMargin = ReflowSettings.PAGE_MARGINS[it])) }
                            }
                            OptionRow("Indentation") {
                                Segmented(
                                    options = listOf("off", "on"),
                                    selected = if (settings.detectIndent) 1 else 0, enabled = reflowOn
                                ) { onChange(settings.copy(detectIndent = it == 1)) }
                            }
                        } else {
                            OptionRow("Typeface") {
                                Segmented(
                                    options = listOf("serif", "sans"),
                                    selected = if (settings.useSerif) 0 else 1, enabled = reflowOn
                                ) { onChange(settings.copy(useSerif = it == 0)) }
                            }
                        }
                    }

                    ReflowTab.MORE -> {
                        if (nativeAvailable) {
                            OptionRow("Engine") {
                                Segmented(
                                    options = listOf("K2pdfopt", "text"),
                                    selected = if (settings.useNativeEngine) 0 else 1, enabled = reflowOn
                                ) { onChange(settings.copy(useNativeEngine = it == 0)) }
                            }
                        }
                        OptionRow("Columns") {
                            Segmented(
                                options = if (nativeActive) listOf("1", "2", "3", "4") else listOf("1", "2", "3"),
                                selected = settings.maxColumns - 1, enabled = reflowOn
                            ) { onChange(settings.copy(maxColumns = it + 1)) }
                        }
                        OptionRow("Direction") {
                            Segmented(
                                options = listOf("LTR", "RTL"),
                                selected = if (settings.rtl) 1 else 0, enabled = reflowOn
                            ) { onChange(settings.copy(rtl = it == 1)) }
                        }
                        if (nativeActive) {
                            OptionRow("Quality") {
                                Segmented(
                                    options = listOf("low", "default", "high"),
                                    selected = ReflowSettings.QUALITIES.indexOfFirst { kotlin.math.abs(it - settings.quality) < 0.01f },
                                    enabled = reflowOn
                                ) { onChange(settings.copy(quality = ReflowSettings.QUALITIES[it])) }
                            }
                            OptionRow("Contrast") {
                                Segmented(
                                    options = ReflowSettings.CONTRASTS.map { "%.1f".format(it) },
                                    selected = ReflowSettings.CONTRASTS.indexOfFirst { kotlin.math.abs(it - settings.contrast) < 0.01f },
                                    enabled = reflowOn
                                ) { onChange(settings.copy(contrast = ReflowSettings.CONTRASTS[it])) }
                            }
                            OptionRow("Page crop") {
                                Segmented(
                                    options = listOf("none", "auto"),
                                    selected = if (settings.pageCrop) 1 else 0, enabled = reflowOn
                                ) { onChange(settings.copy(pageCrop = it == 1)) }
                            }
                            OptionRow("Colour") {
                                Segmented(
                                    options = listOf("gray", "colour"),
                                    selected = if (settings.colorOutput) 1 else 0, enabled = reflowOn
                                ) { onChange(settings.copy(colorOutput = it == 1)) }
                            }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TextButton(
                                enabled = reflowOn,
                                onClick = { onChange(ReflowSettings(enabled = settings.enabled, useNativeEngine = settings.useNativeEngine)) }
                            ) { Text("Reset to defaults") }
                        }
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            // bottom tab strip
            Row(Modifier.fillMaxWidth().height(52.dp)) {
                ReflowTab.entries.forEachIndexed { i, t ->
                    val sel = tab == i
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clickable { tab = i },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            t.icon, contentDescription = t.name,
                            tint = if (sel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (sel) {
                            Box(
                                Modifier
                                    .align(Alignment.TopCenter)
                                    .width(36.dp)
                                    .height(3.dp)
                                    .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(bottomStart = 3.dp, bottomEnd = 3.dp))
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FontPresetRow(settings: ReflowSettings, enabled: Boolean, onPick: (Float) -> Unit) {
    val sel = settings.presetIndex()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.38f)
            .horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        ReflowSettings.FONT_SCALE_PRESETS.forEachIndexed { i, v ->
            Text(
                text = "%.1f".format(v),
                fontSize = ReflowSettings.FONT_SCALE_DISPLAY_SP[i].sp,
                fontWeight = if (i == sel) FontWeight.Bold else FontWeight.Normal,
                textDecoration = if (i == sel) TextDecoration.Underline else null,
                color = if (i == sel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable(enabled = enabled) { onPick(v) }
                    .padding(vertical = 4.dp)
            )
        }
    }
}

@Composable
private fun OptionRow(label: String, content: @Composable () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.width(92.dp)
        )
        Box(Modifier.weight(1f)) { content() }
    }
}

@Composable
private fun CellText(text: String, tint: androidx.compose.ui.graphics.Color) {
    Text(text, color = tint, fontSize = 14.sp, textAlign = TextAlign.Center, maxLines = 1)
}

@Composable
private fun Segmented(options: List<String>, selected: Int, enabled: Boolean, onSelect: (Int) -> Unit) {
    SegmentedCells(options.size, selected, enabled, onSelect) { i, tint -> CellText(options[i], tint) }
}

/** Rounded, outlined multi-segment control; the selected cell is filled grey like KOReader's. */
@Composable
private fun SegmentedCells(
    count: Int,
    selected: Int,
    enabled: Boolean,
    onSelect: (Int) -> Unit,
    cell: @Composable (index: Int, tint: androidx.compose.ui.graphics.Color) -> Unit
) {
    val shape = RoundedCornerShape(10.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(42.dp)
            .alpha(if (enabled) 1f else 0.38f)
            .clip(shape)
            .border(BorderStroke(1.dp, MaterialTheme.colorScheme.outline), shape)
    ) {
        for (i in 0 until count) {
            val isSel = i == selected
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .background(if (isSel) MaterialTheme.colorScheme.outline.copy(alpha = 0.55f) else androidx.compose.ui.graphics.Color.Transparent)
                    .clickable(enabled = enabled) { onSelect(i) },
                contentAlignment = Alignment.Center
            ) {
                cell(i, if (isSel) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (i < count - 1) {
                Box(Modifier.width(1.dp).fillMaxHeight().background(MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)))
            }
        }
    }
}
