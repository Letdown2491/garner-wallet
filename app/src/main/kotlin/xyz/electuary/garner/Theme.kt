package xyz.electuary.garner

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/** The colours of electuary.xyz. */
object Palette {
    val paper = Color(0xFF13110C)
    val raised = Color(0xFF1B1811)
    val ink = Color(0xFFEFE9DA)
    val soft = Color(0xFFCDC4AE)
    val muted = Color(0xFF9C937E)
    val rule = Color(0xFF463F30)
    val block = Color(0xFF3A3426)
    val brick = Color(0xFFB5401C)
    val onBrick = Color(0xFFFDF8EC)
    val warning = Color(0xFFEC8A63)
    val gold = Color(0xFFDCB562)
    val good = Color(0xFFB3C27E)
}

@OptIn(ExperimentalTextApi::class)
private fun variable(font: Int, vararg weights: Int) = FontFamily(
    weights.map {
        Font(font, FontWeight(it), variationSettings = FontVariation.Settings(FontVariation.weight(it)))
    },
)

private val mono = variable(R.font.chivo_mono, 400, 500, 800)
private val serif = variable(R.font.newsreader, 400, 500)

object Type {
    val body = TextStyle(fontFamily = serif, fontSize = 18.sp, lineHeight = 25.sp, color = Palette.ink)
    val amount = TextStyle(fontFamily = mono, fontWeight = FontWeight(800), fontSize = 44.sp, letterSpacing = (-0.05).em)
    val title = TextStyle(fontFamily = mono, fontWeight = FontWeight(800), fontSize = 22.sp, letterSpacing = (-0.03).em)
    val heading = TextStyle(fontFamily = mono, fontWeight = FontWeight(800), fontSize = 16.sp, letterSpacing = (-0.02).em)
    val strong = TextStyle(fontFamily = mono, fontWeight = FontWeight(800), fontSize = 15.sp)
    val data = TextStyle(fontFamily = mono, fontWeight = FontWeight(500), fontSize = 16.sp, lineHeight = 25.sp)
    val small = TextStyle(fontFamily = mono, fontSize = 13.sp, lineHeight = 18.sp)
}

@Composable
fun ExampleTheme(content: @Composable () -> Unit) {
    val colors = darkColorScheme(
        primary = Palette.brick,
        onPrimary = Palette.onBrick,
        background = Palette.paper,
        surface = Palette.paper,
        onSurface = Palette.ink,
        error = Palette.warning,
    )
    MaterialTheme(colors) {
        Surface(Modifier.fillMaxSize(), color = Palette.paper, contentColor = Palette.ink) {
            CompositionLocalProvider(LocalTextStyle provides Type.body, content = content)
        }
    }
}

/** A screen with a title, content that scrolls, and buttons that stay at the bottom. */
@Composable
fun Page(
    title: String?,
    onBack: (() -> Unit)? = null,
    actions: (@Composable ColumnScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) = Column(Modifier.fillMaxSize().safeDrawingPadding()) {
    if (title != null) Row(
        Modifier.heightIn(min = 64.dp).padding(horizontal = 24.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            IconButton(onBack, Modifier.offset(x = (-14).dp)) {
                Icon(painterResource(R.drawable.back), "Back")
            }
        }
        Text(title, Modifier.offset(x = if (onBack != null) (-8).dp else 0.dp).semantics { heading() }, style = Type.title)
    }
    Column(
        Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp),
        content = content,
    )
    if (actions != null) {
        Column(Modifier.padding(24.dp, 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = actions)
    }
}

enum class Look { MAIN, LINE, QUIET }

@Composable
fun Action(text: String, modifier: Modifier = Modifier.fillMaxWidth(), look: Look = Look.MAIN, enabled: Boolean = true, onClick: () -> Unit) {
    val main = look == Look.MAIN
    Button(
        onClick,
        modifier.heightIn(min = if (look == Look.QUIET) 48.dp else 54.dp),
        enabled,
        shape = RectangleShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = if (main) Palette.brick else Color.Transparent,
            contentColor = if (main) Palette.onBrick else Palette.ink,
            disabledContainerColor = if (main) Palette.block else Color.Transparent,
            disabledContentColor = Palette.muted,
        ),
        border = when {
            main -> null
            !enabled -> BorderStroke(1.dp, Palette.rule)
            look == Look.LINE -> BorderStroke(2.dp, Palette.ink)
            else -> BorderStroke(1.dp, Palette.muted)
        },
        contentPadding = PaddingValues(16.dp, 8.dp),
    ) { Text(text, style = if (look == Look.QUIET) Type.small.copy(fontSize = 14.sp) else Type.strong) }
}

// The newer text field needs a state object for each field, which this app has no other use for.
@Suppress("DEPRECATION")
@Composable
fun Field(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    hint: String = "",
    enabled: Boolean = true,
    lines: Int = 1,
    keyboard: KeyboardOptions = KeyboardOptions.Default,
) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Text(label, style = Type.small, color = Palette.soft)
    BasicTextField(
        value,
        onChange,
        Modifier.fillMaxWidth().semantics { contentDescription = label },
        enabled = enabled,
        textStyle = Type.data.copy(color = if (enabled) Palette.ink else Palette.muted),
        keyboardOptions = keyboard,
        singleLine = lines == 1,
        minLines = lines,
        cursorBrush = SolidColor(Palette.gold),
        decorationBox = { text ->
            androidx.compose.foundation.layout.Box(
                Modifier.background(Palette.raised)
                    .border(1.dp, if (enabled) Palette.muted else Palette.rule)
                    .padding(14.dp),
            ) {
                if (value.isEmpty()) Text(hint, style = Type.data, color = Palette.muted)
                text()
            }
        },
    )
}

@Composable
fun CheckRow(text: String, checked: Boolean, onChange: (Boolean) -> Unit) =
    // The whole row is the control, so tapping its words works too.
    Row(Modifier.fillMaxWidth().toggleable(checked, role = Role.Checkbox, onValueChange = onChange), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(
            checked,
            null,
            Modifier.offset(x = (-12).dp).size(48.dp),
            colors = CheckboxDefaults.colors(Palette.gold, Palette.muted, Palette.paper),
        )
        Text(text, Modifier.offset(x = (-8).dp))
    }

@Composable
fun Message(text: String?, color: Color = Palette.warning) {
    if (text != null) Text(text, color = color)
}
