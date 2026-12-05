package dev.ilgax.crushmobile.feature.chat

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp

/** Copies text to the clipboard (D52). */
@Composable
internal fun rememberCopier(): (String) -> Unit {
    val clipboard = LocalClipboardManager.current
    return remember(clipboard) { { text: String -> clipboard.setText(AnnotatedString(text)) } }
}

/** A small copy button for the corner of a code block or tool output. */
@Composable
internal fun CopyButton(text: String, modifier: Modifier = Modifier) {
    val copy = rememberCopier()
    IconButton({ copy(text) }, modifier.size(40.dp)) { Icon(ChatIcons.Copy, "Copy", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
}

/** Long-press on a message for Copy and Select text (D52). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun MessageMenu(text: String, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var select by remember { mutableStateOf(false) }
    val copy = rememberCopier()
    Box(modifier.combinedClickable(onClick = {}, onLongClick = { menu = true })) {
        content()
        DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem({ Text("Copy") }, { copy(text); menu = false }, Modifier.heightIn(min = 48.dp))
            DropdownMenuItem({ Text("Select text") }, { menu = false; select = true }, Modifier.heightIn(min = 48.dp))
        }
    }
    if (select) SelectTextSheet(text) { select = false }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SelectTextSheet(text: String, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp).padding(bottom = 16.dp).verticalScroll(rememberScrollState())) {
            SelectionContainer { Text(text, style = MaterialTheme.typography.bodyLarge) }
        }
    }
}
