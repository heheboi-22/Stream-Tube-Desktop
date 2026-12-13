package com.streamtube.app.ui

import kotlinx.serialization.Serializable

@Serializable object HomeRoute
@Serializable object ShortsRoute
@Serializable object SubscriptionsRoute
@Serializable object LibraryRoute
@Serializable data class SearchRoute(val query: String? = null)
@Serializable data class ChannelRoute(val url: String, val name: String? = null)
@Serializable data class PlaylistRoute(val url: String)
@Serializable data class LocalPlaylistRoute(val id: Long)
@Serializable object HistoryRoute
@Serializable object DownloadsRoute
@Serializable object ChannelsRoute
@Serializable data class SettingsRoute(val category: String? = null)
@Serializable object ShortsViewerRoute
@Serializable object AccountRoute
@Serializable object WebSignInRoute
