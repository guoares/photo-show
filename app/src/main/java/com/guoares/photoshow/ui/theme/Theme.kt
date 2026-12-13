package com.guoares.photoshow.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val GalleryBackground = Color(0xFF0A0B0E)
val GallerySurface = Color(0xFF141821)
val GallerySurfaceVariant = Color(0xFF1E2433)
val GalleryAccent = Color(0xFFE8B86D)
val GallerySecondary = Color(0xFF6BA6D8)
val GalleryTextPrimary = Color(0xFFF3F5F8)
val GalleryTextSecondary = Color(0xFFA8B1C2)

private val PhotoShowColorScheme = darkColorScheme(
    primary = GalleryAccent,
    onPrimary = Color(0xFF1A1408),
    secondary = GallerySecondary,
    onSecondary = Color(0xFF0B1926),
    background = GalleryBackground,
    onBackground = GalleryTextPrimary,
    surface = GallerySurface,
    onSurface = GalleryTextPrimary,
    surfaceVariant = GallerySurfaceVariant,
    onSurfaceVariant = GalleryTextSecondary,
    error = Color(0xFFEF6C6C)
)

@Composable
fun PhotoShowTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = PhotoShowColorScheme,
        content = content
    )
}
