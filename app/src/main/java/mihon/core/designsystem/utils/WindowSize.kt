package mihon.core.designsystem.utils

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp

@Composable
@ReadOnlyComposable
fun isMediumWidthWindow(): Boolean {
    val size = LocalWindowInfo.current.containerDpSize
    return size.width > MediumWidthWindowSize
}

@Composable
@ReadOnlyComposable
fun isExpandedWidthWindow(): Boolean {
    val size = LocalWindowInfo.current.containerDpSize
    return size.width > ExpandedWidthWindowSize
}

val MediumWidthWindowSize = 600.dp
val ExpandedWidthWindowSize = 840.dp
