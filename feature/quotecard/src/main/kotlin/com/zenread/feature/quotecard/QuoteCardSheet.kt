package com.zenread.feature.quotecard

import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDateTime
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/**
 * Preview sheet for a quote card: pick a style, choose whether to include the note, then share
 * the PNG or save it to the gallery. The preview is the exported image itself (the same recorded
 * layer, scaled down), so what the user sees is what gets shared.
 */
@Composable
fun QuoteCardSheet(content: QuoteCardContent, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var style by rememberSaveable { mutableStateOf(QuoteCardStyle.PAPER) }
    var includeNote by rememberSaveable { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    val layer = rememberGraphicsLayer()
    val colors = style.colors()

    val chooserTitle = stringResource(R.string.quotecard_title)
    val toast = { message: Int -> Toast.makeText(context, message, Toast.LENGTH_SHORT).show() }

    /** The current card as PNG bytes, or null (with a message) when it cannot be rendered. */
    suspend fun render(): ByteArray? {
        val png = if (layer.size == IntSize.Zero) {
            null
        } else {
            runCatching { QuoteCardExport.encodePng(layer.toImageBitmap()) }.getOrNull()
        }
        if (png == null) toast(R.string.quotecard_failed)
        return png
    }

    // Android 8–9: no MediaStore folder without a storage permission, so let the user pick a file.
    var pendingPng by remember { mutableStateOf<ByteArray?>(null) }
    val createDocument = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { uri ->
        val png = pendingPng
        pendingPng = null
        if (uri == null || png == null) return@rememberLauncherForActivityResult
        scope.launch {
            val ok = QuoteCardExport.writeTo(context, uri, png)
            toast(if (ok) R.string.quotecard_saved_file else R.string.quotecard_failed)
        }
    }

    fun runBusy(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                block()
            } finally {
                busy = false
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(start = 24.dp, end = 24.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(stringResource(R.string.quotecard_title), style = MaterialTheme.typography.titleLarge)
            CardPreview(
                layer = layer,
                modifier = Modifier.fillMaxWidth().heightIn(max = 460.dp),
            ) {
                QuoteCard(content = content, showNote = includeNote && content.hasNote, colors = colors)
            }
            StylePicker(selected = style, onPick = { style = it })
            if (content.hasNote) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleable(value = includeNote, role = Role.Switch, onValueChange = { includeNote = it })
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.quotecard_include_note),
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.weight(1f),
                    )
                    Switch(checked = includeNote, onCheckedChange = null)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        runBusy {
                            val png = render() ?: return@runBusy
                            val name = QuoteCardFiles.galleryName(LocalDateTime.now())
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                val ok = QuoteCardExport.saveToGallery(context, png, name)
                                toast(if (ok) R.string.quotecard_saved else R.string.quotecard_failed)
                            } else {
                                pendingPng = png
                                createDocument.launch(name)
                            }
                        }
                    },
                ) { Text(stringResource(R.string.quotecard_save)) }
                Button(
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        runBusy {
                            val png = render() ?: return@runBusy
                            runCatching { QuoteCardExport.share(context, png, chooserTitle) }
                                .onFailure { toast(R.string.quotecard_failed) }
                        }
                    },
                ) { Text(stringResource(R.string.quotecard_share)) }
            }
        }
    }
}

/**
 * Lays [card] out at the fixed export width and density, records it into [layer] and shows that
 * recording scaled down to fit the available space.
 */
@Composable
private fun CardPreview(layer: GraphicsLayer, modifier: Modifier = Modifier, card: @Composable () -> Unit) {
    val corner = with(LocalDensity.current) { 16.dp.toPx() }
    val shadow = with(LocalDensity.current) { 2.dp.toPx() }
    Layout(
        modifier = modifier,
        content = {
            CompositionLocalProvider(LocalDensity provides QuoteCardSize.density) {
                Box(
                    Modifier.drawWithContent {
                        layer.record { this@drawWithContent.drawContent() }
                        drawLayer(layer)
                    },
                ) { card() }
            }
        },
    ) { measurables, constraints ->
        val placeable = measurables.single().measure(
            Constraints(minWidth = QuoteCardSize.WIDTH_PX, maxWidth = QuoteCardSize.WIDTH_PX),
        )
        val maxHeight = if (constraints.hasBoundedHeight) constraints.maxHeight else Int.MAX_VALUE
        val scale = min(
            constraints.maxWidth.toFloat() / placeable.width,
            maxHeight.toFloat() / placeable.height.coerceAtLeast(1),
        )
        val width = constraints.maxWidth
        val height = (placeable.height * scale).roundToInt()
        layout(width, height) {
            val x = ((width - placeable.width * scale) / 2f).roundToInt()
            placeable.placeWithLayer(x, 0) {
                scaleX = scale
                scaleY = scale
                transformOrigin = TransformOrigin(0f, 0f)
                // Shape and elevation are in the card's own (unscaled) pixels.
                shape = RoundedCornerShape(CornerSize(corner / scale))
                clip = true
                shadowElevation = shadow / scale
            }
        }
    }
}

@Composable
private fun StylePicker(selected: QuoteCardStyle, onPick: (QuoteCardStyle) -> Unit) {
    val groupLabel = stringResource(R.string.quotecard_style)
    Row(
        modifier = Modifier.fillMaxWidth().selectableGroup().semantics { contentDescription = groupLabel },
        horizontalArrangement = Arrangement.SpaceEvenly,
    ) {
        QuoteCardStyle.entries.forEach { style ->
            val colors = style.colors()
            val isSelected = style == selected
            Column(
                modifier = Modifier
                    .selectable(selected = isSelected, role = Role.RadioButton, onClick = { onPick(style) })
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .border(
                            width = if (isSelected) 3.dp else 1.dp,
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.outlineVariant
                            },
                            shape = CircleShape,
                        )
                        .padding(if (isSelected) 5.dp else 1.dp)
                        .background(colors.background, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("Aa", color = colors.text, fontFamily = FontFamily.Serif, fontSize = 15.sp)
                }
                Text(
                    stringResource(style.label),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
