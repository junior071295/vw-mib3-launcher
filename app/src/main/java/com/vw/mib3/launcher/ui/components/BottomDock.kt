package com.vw.mib3.launcher.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vw.mib3.launcher.ui.theme.VwColors
import com.vw.mib3.launcher.viewmodel.DockTab

/**
 * 72dp bottom dock with 5 flat rectangular buttons (0dp corner radius) distributed evenly:
 * "Inicio", "Clúster", "Móvil", "Servicios", "Ajustes".
 * - Inactive: thin red outline (#E50914), red icon & text on dark background.
 * - Active: graphite gray (#2A2A2A) background with pure white (#FFFFFF) icon & text.
 */
@Composable
fun BottomDock(
    activeTab: DockTab,
    onSelectTab: (DockTab) -> Unit,
    onLaunchMobile: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(72.dp)
            .background(VwColors.DeepBlack)
    ) {
        DockItem(
            label = "Inicio",
            icon = Icons.Default.Home,
            selected = activeTab == DockTab.INICIO,
            onClick = { onSelectTab(DockTab.INICIO) },
            modifier = Modifier.weight(1f)
        )
        DockItem(
            label = "Clúster",
            icon = Icons.Default.Speed,
            selected = activeTab == DockTab.CLUSTER,
            onClick = { onSelectTab(DockTab.CLUSTER) },
            modifier = Modifier.weight(1f)
        )
        DockItem(
            label = "Móvil",
            icon = Icons.Default.PhoneAndroid,
            selected = false,
            onClick = onLaunchMobile,
            modifier = Modifier.weight(1f)
        )
        DockItem(
            label = "Servicios",
            icon = Icons.Default.Build,
            selected = activeTab == DockTab.SERVICIOS,
            onClick = { onSelectTab(DockTab.SERVICIOS) },
            modifier = Modifier.weight(1f)
        )
        DockItem(
            label = "Ajustes",
            icon = Icons.Default.Settings,
            selected = activeTab == DockTab.AJUSTES,
            onClick = { onSelectTab(DockTab.AJUSTES) },
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun DockItem(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bgColor = if (selected) VwColors.GraphiteActive else VwColors.DockInactiveBg
    val contentColor = if (selected) VwColors.PureWhite else VwColors.GtiRed
    val borderColor = if (selected) VwColors.MetallicBorder else VwColors.GtiRed.copy(alpha = 0.72f)

    Box(
        modifier = modifier
            .fillMaxHeight()
            .background(bgColor, shape = RectangleShape)
            .border(width = 1.dp, color = borderColor, shape = RectangleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        // Subtle GTI top active bar when selected
        if (selected) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .height(2.dp)
                    .background(VwColors.GtiRed)
            )
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = contentColor,
                modifier = Modifier.size(26.dp)
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = label.uppercase(),
                color = contentColor,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.1.sp
            )
        }
    }
}
