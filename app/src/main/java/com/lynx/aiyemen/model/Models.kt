package com.lynx.aiyemen.model

data class ChatMessage(
    val isUser: Boolean,
    val sender: String,
    var text: String,
    var meta: String = ""
)

data class HfModelInfo(
    val id: String,
    val task: String,
    val downloads: Long,
    val likes: Long
)
