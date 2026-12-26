package plateit

import android.app.DatePickerDialog
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.*
import java.time.LocalDate
import java.time.format.DateTimeFormatter

val shape = RoundedCornerShape(6.dp)
val colors @Composable get() = MaterialTheme.colorScheme
val muted @Composable get() = colors.onSurfaceVariant
val macroColors @Composable get() = if (colors.onSurface == Color(0xff141414)) listOf(Color(0xff007e76),Color(0xffc04073),Color(0xffac6800)) else listOf(Color(0xff48c9bc),Color(0xffef89ac),Color(0xffefb652))
val macros = listOf("carbs", "fat", "protein")

@Composable fun Page(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
}
@Composable fun Group(content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(8.dp), color = colors.surface, border = BorderStroke(1.dp, colors.outlineVariant)) { Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), content = content) }
}
@Composable fun Heading(text: String) = Text(text, Modifier.semantics { heading() }, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
@Composable fun Hint(text: String) = Text(text, color = muted, fontSize = 12.sp, lineHeight = 17.sp)
@Composable fun ErrorHint(text: String) = Text(text, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = colors.error, fontSize = 12.sp, lineHeight = 17.sp)
@Composable fun Item(label: String, detail: String = "", value: String = "", onClick: (() -> Unit)? = null) =
    Item(null, label, detail, value, onClick)
@Composable fun Item(icon: ImageVector?, label: String, detail: String = "", value: String = "", onClick: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).heightIn(min = 48.dp).padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (icon != null) Icon(icon, null, Modifier.size(20.dp))
        Column(Modifier.weight(1f)) { Text(label); if (detail.isNotBlank()) Hint(detail) }
        if (value.isNotBlank()) Text(value, color = muted, modifier = Modifier.widthIn(max = 155.dp))
        if (onClick != null) Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, Modifier.size(18.dp), tint = muted)
    }
}
@Composable fun Action(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Button(onClick, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = enabled, shape = shape) { Text(label) }
}
@Composable fun Field(label: String, value: String, number: Boolean = false, secret: Boolean = false, onChange: (String) -> Unit) {
    val fill = if (colors.onSurface == Color(0xff141414)) Color(0xffeaeaea) else Color(0xff2a2a2a)
    OutlinedTextField(value, onChange, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true, shape = shape,
        colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = fill, focusedContainerColor = fill, unfocusedBorderColor = colors.outlineVariant),
        keyboardOptions = KeyboardOptions(keyboardType = when { number -> KeyboardType.Decimal; secret -> KeyboardType.Password; else -> KeyboardType.Text }),
        visualTransformation = if (secret) androidx.compose.ui.text.input.PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None)
}
@Composable fun Choices(labels: List<String>, selected: String, enabled: Boolean = true, select: (String) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        labels.forEach { label -> FilterChip(label == selected, { select(label) }, { Text(label) }, enabled = enabled, shape = shape) }
    }
}
@Composable fun Toggle(label: String, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(value = enabled, role = Role.Switch, onValueChange = onChange).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f)); Switch(checked = enabled, onCheckedChange = null)
    }
}
@Composable fun DateButton(date: LocalDate, select: (LocalDate) -> Unit) {
    val context = LocalContext.current
    TextButton({ DatePickerDialog(context, { _, y,m,d -> select(LocalDate.of(y,m+1,d)) }, date.year, date.monthValue-1, date.dayOfMonth).show() }) { Text(date.format(DateTimeFormatter.ofPattern("EEE, d MMM yyyy"))) }
}
@Composable fun Confirm(title: String, detail: String, dismiss: () -> Unit, confirm: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss, title = { Heading(title) }, text = { Text(detail) }, shape = shape,
        dismissButton = { TextButton(dismiss) { Text("Cancel") } }, confirmButton = { TextButton(confirm) { Text("Confirm") } })
}
