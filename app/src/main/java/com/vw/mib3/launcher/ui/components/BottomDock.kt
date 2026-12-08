package com.vw.mib3.launcher.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vw.mib3.launcher.ui.theme.VwColors
import com.vw.mib3.launcher.ui.theme.VwExpressiveMotion
import com.vw.mib3.launcher.viewmodel.DockTab

/**
 * 72dp bottom dock combining VW MIB3 / GTI OEM precision with Material 3 Expressive
 * spring-morphing pill capsules, tactile press compression, and lively icon bounce.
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
            .background(VwColors.DeepBlack.copy(alpha = 0.96f))
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(
                    Brush.horizontalGradient(
                        listOf(
                            VwColors.GtiRed.copy(alpha = 0.45f),
                            VwColors.GtiRed.copy(alpha = 0.95f),
                            VwColors.GtiRed.copy(alpha = 0.45f)
                        )
                    )
                )
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(horizontal = 16.dp, vertical = 7.dp),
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
                label = "Apps",
                icon = Icons.Outlined.Apps,
                selected = activeTab == DockTab.APPS,
                onClick = { onSelectTab(DockTab.APPS) },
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
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()

    val pressScale by animateFloatAsState(
        targetValue = if (isPressed) 0.92f else 1f,
        animationSpec = VwExpressiveMotion.fastSpatialFloat(),
        label = "dock_press_scale"
    )
    val iconScale by animateFloatAsState(
        targetValue = when {
            isPressed -> 0.90f
            selected -> 1.12f
            else -> 1.0f
        },
        animationSpec = VwExpressiveMotion.fastSpatialFloat(),
        label = "dock_icon_scale"
    )
    val cornerRadius by animateDpAsState(
        targetValue = when {
            isPressed -> 10.dp
            selected -> 18.dp
            else -> 12.dp
        },
        animationSpec = VwExpressiveMotion.fastSpatialDp(),
        label = "dock_corner"
    )
    val bgColor by animateColorAsState(
        targetValue = when {
            selected -> VwColors.GtiRed.copy(alpha = 0.22f)
            isPressed -> VwColors.GraphiteActive
            else -> VwColors.DockInactiveBg
        },
        animationSpec = VwExpressiveMotion.fastEffectsColor(),
        label = "dock_bg"
    )
    val contentColor by animateColorAsState(
        targetValue = if (selected) VwColors.PureWhite else VwColors.GtiRed,
        animationSpec = VwExpressiveMotion.fastEffectsColor(),
        label = "dock_content"
    )
    val borderColor by animateColorAsState(
        targetValue = when {
            selected -> VwColors.GtiRed
            isPressed -> VwColors.GtiRed.copy(alpha = 0.9f)
            else -> VwColors.MetallicBorder
        },
        animationSpec = VwExpressiveMotion.fastEffectsColor(),
        label = "dock_border"
    )

    val shape = RoundedCornerShape(cornerRadius)
    Box(
        modifier = modifier
            .fillMaxHeight()
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
            .clip(shape)
            .background(bgColor, shape = shape)
            .border(width = if (selected) 1.25.dp else 1.dp, color = borderColor, shape = shape)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick
            ),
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
                modifier = Modifier
                    .size(25.dp)
                    .graphicsLayer {
                        scaleX = iconScale
                        scaleY = iconScale
                    }
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = label,
                color = contentColor,
                fontSize = 12.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                letterSpacing = 0.4.sp
            )
        }
    }
}
