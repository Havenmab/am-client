package com.ljyh.mei.ui.screen.main.home

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.ljyh.mei.R
import com.ljyh.mei.ui.screen.source.SourceFeedScreen
import com.ljyh.mei.source.api.FeedKind

@Composable
fun HomeScreen() = SourceFeedScreen(stringResource(R.string.app_tab_home), FeedKind.HOME)
