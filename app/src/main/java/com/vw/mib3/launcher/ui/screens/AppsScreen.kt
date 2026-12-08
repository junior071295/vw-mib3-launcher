package com.vw.mib3.launcher.ui.screens

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vw.mib3.launcher.ui.components.MibPanel
import com.vw.mib3.launcher.ui.theme.VwColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private enum class AppCategory(val label: String) {
    ALL("Todas"),
    MEDIA("Música"),
    NAVI("Navegación"),
    SYSTEM("Sistema")
}

private data class InstalledAppItem(
    val packageName: String,
    val label: String,
    val icon: ImageBitmap,
    val category: AppCategory
)

/**
 * VW MIB3 / GTI OEM Automotive App Launcher Screen (1280x800 landscape grid).
 * Lists all launchable installed applications with quick category filters & instant touch launch.
 */
@Composable
fun AppsScreen(
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var allApps by remember { mutableStateOf<List<InstalledAppItem>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var searchQuery by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf(AppCategory.ALL) }

    LaunchedEffect(Unit) {
        allApps = withContext(Dispatchers.IO) { loadLaunchableApps(context) }
        isLoading = false
    }

    val filteredApps = remember(allApps, searchQuery, selectedCategory) {
        val q = searchQuery.trim().lowercase()
        allApps.filter { app ->
            val catMatch = selectedCategory == AppCategory.ALL || app.category == selectedCategory
            val queryMatch = q.isEmpty() ||
                app.label.lowercase().contains(q) ||
                app.packageName.lowercase().contains(q)
            catMatch && queryMatch
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 18.dp, vertical = 12.dp)
    ) {
        MibPanel(
            modifier = Modifier.fillMaxSize(),
            backgroundColor = Color(0xDF101012),
            borderColor = VwColors.MetallicBorder
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 18.dp, vertical = 14.dp)
            ) {
                // Header Row: Title + Category Filter Chips + Quick Search
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Apps,
                            contentDescription = null,
                            tint = VwColors.GtiRed,
                            modifier = Modifier.size(22.dp)
                        )
                        Text(
                            text = "APLICACIONES (${filteredApps.size})",
                            color = VwColors.PureWhite,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.2.sp
                        )

                        Spacer(modifier = Modifier.width(8.dp))

                        AppCategory.entries.forEach { cat ->
                            val active = selectedCategory == cat
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(if (active) VwColors.GtiRed else VwColors.DeepBlack)
                                    .border(
                                        width = 1.dp,
                                        color = if (active) VwColors.GtiRed else VwColors.MetallicBorder,
                                        shape = RoundedCornerShape(4.dp)
                                    )
                                    .clickable { selectedCategory = cat }
                                    .padding(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = cat.label.uppercase(),
                                    color = if (active) VwColors.PureWhite else VwColors.TextSecondary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 0.8.sp
                                )
                            }
                        }
                    }

                    // Compact Search Box
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        singleLine = true,
                        placeholder = {
                            Text("Buscar app...", color = VwColors.TextMuted, fontSize = 13.sp)
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Default.Search,
                                contentDescription = null,
                                tint = VwColors.TextSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        },
                        trailingIcon = {
                            if (searchQuery.isNotEmpty()) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Limpiar",
                                    tint = VwColors.TextSecondary,
                                    modifier = Modifier
                                        .size(18.dp)
                                        .clickable { searchQuery = "" }
                                )
                            }
                        },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = VwColors.GtiRed,
                            unfocusedBorderColor = VwColors.MetallicBorder,
                            focusedTextColor = VwColors.PureWhite,
                            unfocusedTextColor = VwColors.PureWhite,
                            cursorColor = VwColors.GtiRed
                        ),
                        shape = RoundedCornerShape(4.dp),
                        modifier = Modifier
                            .width(260.dp)
                            .height(48.dp)
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))

                when {
                    isLoading -> {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator(color = VwColors.GtiRed)
                        }
                    }

                    filteredApps.isEmpty() -> {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "No se encontraron aplicaciones",
                                color = VwColors.TextMuted,
                                fontSize = 15.sp
                            )
                        }
                    }

                    else -> {
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(6),
                            contentPadding = PaddingValues(bottom = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.fillMaxSize()
                        ) {
                            items(filteredApps, key = { it.packageName }) { app ->
                                AppLauncherTile(
                                    app = app,
                                    onClick = { launchInstalledApp(context, app) }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AppLauncherTile(
    app: InstalledAppItem,
    onClick: () -> Unit
) {
    com.vw.mib3.launcher.ui.theme.ExpressiveVwButton(
        onClick = onClick,
        restCornerRadius = 16.dp,
        pressedCornerRadius = 9.dp,
        backgroundColor = Color(0xCC0A0B0D),
        modifier = Modifier
            .fillMaxWidth()
            .height(124.dp)
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp)
        ) {
            Image(
                bitmap = app.icon,
                contentDescription = app.label,
                modifier = Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(14.dp))
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = app.label,
                color = VwColors.PureWhite,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                lineHeight = 16.sp
            )
        }
    }
}

private fun launchInstalledApp(context: Context, app: InstalledAppItem) {
    val intent = context.packageManager.getLaunchIntentForPackage(app.packageName)
    if (intent != null) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(context, "No se pudo abrir ${app.label}", Toast.LENGTH_SHORT).show()
        }
    }
}

private fun loadLaunchableApps(context: Context): List<InstalledAppItem> {
    val pm = context.packageManager
    val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
        addCategory(Intent.CATEGORY_LAUNCHER)
    }
    val resolveInfos = pm.queryIntentActivities(mainIntent, 0)
    val myPkg = context.packageName

    return resolveInfos
        .mapNotNull { info ->
            val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
            if (pkg == myPkg) return@mapNotNull null
            val label = info.loadLabel(pm)?.toString()?.trim().takeIf { !it.isNullOrBlank() } ?: pkg
            val drawable = try {
                info.loadIcon(pm)
            } catch (_: Exception) {
                null
            } ?: return@mapNotNull null

            InstalledAppItem(
                packageName = pkg,
                label = label,
                icon = drawableToImageBitmap(drawable),
                category = classifyApp(pkg, label)
            )
        }
        .distinctBy { it.packageName }
        .sortedWith(
            compareBy<InstalledAppItem> { priorityRank(it.packageName) }
                .thenBy { it.label.lowercase() }
        )
}

private fun priorityRank(pkg: String): Int {
    val l = pkg.lowercase()
    return when {
        l.contains("zlink") || l.contains("carlink") -> 0
        l.contains("maps") || l.contains("waze") -> 1
        l.contains("spotify") || l.contains("apple.android.music") || l.contains("youtube.music") -> 2
        l.contains("youtube") || l.contains("bitchord") || l.contains("radio") || l.contains("tw.bt") -> 3
        else -> 10
    }
}

private fun classifyApp(pkg: String, label: String): AppCategory {
    val l = "$pkg $label".lowercase()
    return when {
        l.contains("spotify") || l.contains("music") || l.contains("radio") ||
            l.contains("youtube") || l.contains("bitchord") || l.contains("poweramp") ||
            l.contains("deezer") || l.contains("tidal") || l.contains("btmusic") ||
            l.contains("audible") || l.contains("podcast") -> AppCategory.MEDIA

        l.contains("maps") || l.contains("waze") || l.contains("navi") ||
            l.contains("gps") || l.contains("osmand") || l.contains("sygic") ||
            l.contains("zlink") || l.contains("carlink") -> AppCategory.NAVI

        l.contains("settings") || l.contains("com.tw.") || l.contains("com.android.") ||
            l.contains("vending") || l.contains("files") || l.contains("chrome") -> AppCategory.SYSTEM

        else -> AppCategory.SYSTEM
    }
}

private fun drawableToImageBitmap(drawable: Drawable): ImageBitmap {
    if (drawable is BitmapDrawable && drawable.bitmap != null) {
        return drawable.bitmap.asImageBitmap()
    }
    val size = 128
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    drawable.setBounds(0, 0, size, size)
    drawable.draw(canvas)
    return bitmap.asImageBitmap()
}
