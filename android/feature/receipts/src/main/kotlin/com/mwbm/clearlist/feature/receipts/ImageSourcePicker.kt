package com.mwbm.clearlist.feature.receipts

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.Contrast
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText

/**
 * The "where's the photo?" screen the receipt scanner and Scan List share (iOS `ImageSourcePicker`,
 * ViewsComponentsImagePicker.swift:44-96): the viewfinder glyph in [accent], the title and message, then the camera
 * ([onCamera], only when there is one) in the accent, the photo library and, with [onFiles], Files on the style's
 * field colour. [footer] sits at the foot, the rest centred above it (iOS's `safeAreaInset(edge: .bottom)` beside it).
 */
@Composable
internal fun ImageSourcePicker(
    title: String,
    message: String,
    accent: Color,
    cameraTitle: String,
    libraryTitle: String,
    onCamera: (() -> Unit)?,
    onLibrary: () -> Unit,
    onFiles: (() -> Unit)? = null,
    /** A fourth way in that needs no photo (Enter Bill Manually), with its title and test tag (iOS `manualTitle`, `manualIdentifier`). */
    manualTitle: String? = null,
    manualTag: String? = null,
    onManual: (() -> Unit)? = null,
    footer: @Composable () -> Unit = {},
) {
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.weight(1f))
        Symbol("doc.text.viewfinder", 64f, accent)
        Spacer(Modifier.height(32.dp))
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            BasicText(title, Modifier.semantics { heading() }, style = appText(24f, SystemLabel.primary(), FontWeight.Bold))
            BasicText(message, style = appText(16f, ClearlistTheme.colors.textSecondary).copy(textAlign = TextAlign.Center))
        }
        Spacer(Modifier.height(32.dp))
        Column(Modifier.padding(horizontal = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (onCamera != null) SourceButton(cameraTitle, "camera.fill", accent, onCamera)
            SourceButton(libraryTitle, "photo.on.rectangle.angled", null, onLibrary)
            if (onFiles != null) SourceButton(stringResource(R.string.scanner_import_files), "folder.fill", null, onFiles)
            if (manualTitle != null && onManual != null) SourceButton(manualTitle, "square.and.pencil", null, onManual, manualTag)
        }
        Spacer(Modifier.weight(1f))
        footer()
    }
}

/**
 * A source (iOS `ImageSourceButton`): the camera on [accent] (the primary one) with white or black, whichever reads
 * ([Contrast.textOn]); the others on the style's field colour.
 */
@Composable
private fun SourceButton(
    title: String,
    symbol: String,
    accent: Color?,
    onClick: () -> Unit,
    tag: String? = null,
) {
    val tokens = ClearlistTheme.tokens
    val content = if (accent != null) Contrast.textOn(accent) else SystemLabel.primary()
    val shape = RoundedCornerShape(14.dp)
    Row(
        Modifier
            .then(if (tag != null) Modifier.testTag(tag) else Modifier)
            .fillMaxWidth()
            .clip(shape)
            .background(accent ?: tokens.colors.field, shape)
            .clickable(interactionSource = null, indication = ripple(), role = Role.Button, onClick = onClick)
            .padding(vertical = 15.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol(symbol, 16f, content)
        BasicText(title, style = appText(16f, content, FontWeight.SemiBold))
    }
}
