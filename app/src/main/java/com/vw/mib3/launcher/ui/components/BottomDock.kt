package com.vw.mib3.launcher.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.outlined.CarRepair
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vw.mib3.launcher.ui.theme.VwColors
import com.vw.mib3.launcher.viewmodel.DockTab

/**
 * 72dp bottom dock with 5 flat rectangular buttons (0dp corner radius) and smooth
 * color transitions matching VW MIB3 / GTI OEM feel.
 */
@Composable
fun BottomDock(
    activeTab: DockTab,
    onSelectTab: (DockTab) -> Unit,
    onLaunchMobile: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .height(72.dp)
            .background(VwColors.DeepBlack.copy(alpha = 0.95f))
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(
                    Brush.horizontalGradient(
                        listOf(
                            VwColors.GtiRed.copy(alpha = 0.45f),
                            VwColors.GtiRed.copy(alpha = 0.90f),
                            VwColors.GtiRed.copy(alpha = 0.45f)
                        )
                    )
                )
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            DockItem(
                label = "Inicio",
                icon = if (activeTab == DockTab.INICIO) Icons.Filled.Home else Icons.Outlined.Home,
                selected = activeTab == DockTab.INICIO,
                onClick = { onSelectTab(DockTab.INICIO) },
                modifier = Modifier.weight(1f)
            )
            DockItem(
                label = "Clúster",
                icon = Icons.Outlined.Speed,
                selected = activeTab == DockTab.CLUSTER,
                onClick = { onSelectTab(DockTab.CLUSTER) },
                modifier = Modifier.weight(1f)
            )
            DockItem(
                label = "Móvil",
                icon = Icons.Outlined.Smartphone,
                selected = false,
                onClick = onLaunchMobile,
                modifier = Modifier.weight(1f)
            )
            DockItem(
                label = "Servicios",
                icon = Icons.Outlined.CarRepair,
                selected = activeTab == DockTab.SERVICIOS,
                onClick = { onSelectTab(DockTab.SERVICIOS) },
                modifier = Modifier.weight(1f)
            )
            DockItem(
                label = "Ajustes",
                icon = Icons.Outlined.Settings,
                selected = activeTab == DockTab.AJUSTES,
                onClick = { onSelectTab(DockTab.AJUSTES) },
                modifier = Modifier.weight(1f)
            )
        }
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
    val bgColor by animateColorAsState(
        targetValue = if (selected) VwColors.GraphiteActive else VwColors.DockInactiveBg,
        animationSpec = tween(durationMillis = 200),
        label = "dock_bg"
    )
    val contentColor by animateColorAsState(
        targetValue = if (selected) VwColors.PureWhite else VwColors.GtiRed,
        animationSpec = tween(durationMillis = 200),
        label = "dock_content"
    )
    val borderColor by animateColorAsState(
        targetValue = if (selected) VwColors.MetallicBorder else VwColors.GtiRed.copy(alpha = 0.65f),
        animationSpec = tween(durationMillis = 200),
        label = "dock_border"
    )

    Box(
        modifier = modifier
            .fillMaxHeight()
            .background(bgColor, shape = RectangleShape)
            .border(width = 1.dp, color = borderColor, shape = RectangleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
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
            Spacer(modifier = Modifier.height(3.dp))
            Text(
                text = label,
                color = contentColor,
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                letterSpacing = 0.3.sp
            )
        }
    }
}
