package ru.movieq.tv.ui.main

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import ru.movieq.tv.R
import ru.movieq.tv.ui.theme.TvScreenColors

@Composable
internal fun HomeBackdrop(modifier: Modifier) {
    val base = TvScreenColors.background
    Box(modifier) {
        Image(painterResource(R.drawable.home_cinema), contentDescription = null,
            modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(
            0f to base.copy(alpha = .85f), .48f to base.copy(alpha = .50f), 1f to Color.Transparent
        )).background(Brush.verticalGradient(
            0f to base.copy(alpha = .88f), .26f to base.copy(alpha = .10f),
            .56f to Color.Transparent, 1f to base
        )))
    }
}
