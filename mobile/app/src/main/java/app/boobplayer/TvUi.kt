package app.boobplayer

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp

/** A remote-control focus outline. It works without touch and never changes layout size. */
@Composable
fun Modifier.tvFocusRing(
    shape: Shape = RoundedCornerShape(8.dp),
    focusedColor: Color = Color.White,
    focusedFill: Color? = null,
): Modifier {
    var focused by remember { mutableStateOf(false) }
    return onFocusChanged { focused = it.isFocused }
        .then(
            if (focused) {
                Modifier
                    .then(if (focusedFill != null) Modifier.background(focusedFill, shape) else Modifier)
                    .border(2.dp, focusedColor, shape)
            } else Modifier
        )
}
