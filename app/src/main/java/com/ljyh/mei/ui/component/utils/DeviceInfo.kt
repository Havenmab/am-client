package com.ljyh.mei.ui.component.utils

import android.annotation.SuppressLint
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.ui.platform.LocalConfiguration

private const val NearSquareMinAspectRatio = 4f / 5f

@Stable
data class DeviceInfo(
    val screenWidthDp: Int,
    val screenHeightDp: Int,
) {
    private val shortSide = minOf(screenWidthDp, screenHeightDp)
    val isTablet = shortSide >= 600
    val isNearSquare = shortSide >= maxOf(screenWidthDp, screenHeightDp) * NearSquareMinAspectRatio
    val usesWideLayout = screenWidthDp > screenHeightDp || (isTablet && isNearSquare)
    val isLandscape get() = usesWideLayout
    val usesTabletLayout = isTablet && usesWideLayout
}

@SuppressLint("ConfigurationScreenWidthHeight")
@Composable
fun rememberDeviceInfo(): DeviceInfo {
    val configuration = LocalConfiguration.current
    return DeviceInfo(configuration.screenWidthDp, configuration.screenHeightDp)
}
