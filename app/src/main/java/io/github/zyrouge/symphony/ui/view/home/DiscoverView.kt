package io.github.zyrouge.symphony.ui.view.home

import androidx.compose.runtime.Composable
import io.github.zyrouge.symphony.ui.components.LocalHomeContentPadding
import io.github.zyrouge.symphony.ui.helpers.ViewContext
import io.github.zyrouge.symphony.ui.view.mood.MoodContent

@Composable
fun DiscoverView(context: ViewContext) {
    MoodContent(context, LocalHomeContentPadding.current)
}
