package com.cogopro.v2.ui

data class ChatMessage(
    val id: Long,
    val text: String,
    val isUser: Boolean,
    val imagePath: String? = null,
    val badgeText: String? = null,
    val metaText: String? = null
)
