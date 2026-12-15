package com.example.ui.navigation

import kotlinx.serialization.Serializable

@Serializable
object HudRoute

@Serializable
object WaWebRoute

@Serializable
object ProfilesRoute

@Serializable
object CsvConfigRoute

@Serializable
object LogsRoute

@Serializable
data class ProfileBrowserRoute(val profileId: Long)
