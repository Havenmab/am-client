package com.ljyh.mei.ui.screen.search

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.ljyh.mei.R
import com.ljyh.mei.ui.navigation.MeiloXLoadingPage

@Composable
fun SearchLandingScreen(
    sourceViewModel: SourceSearchViewModel = hiltViewModel(key = "source-search-choice"),
    onNavigateBack: (() -> Unit)? = null,
) {
    val providerId by sourceViewModel.searchProviderId.collectAsState()
    if (providerId.isBlank()) MeiloXLoadingPage(stringResource(R.string.app_tab_search), onNavigateBack)
    else SharedSearchLandingScreen(providerId = providerId, onNavigateBack = onNavigateBack)
}
