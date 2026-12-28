package com.vesper.assistant.core.chat_engine

import java.util.UUID

data class ChatAttachment(
    val uriString: String,
    val displayName: String,
    val mimeType: String,
    val base64Data: String? = null,
    val textContent: String? = null
) {
    val isImage: Boolean
        get() = mimeType.startsWith("image/", ignoreCase = true)
}

enum class ChatRole {
    USER,
    ASSISTANT
}

data class ChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val role: ChatRole,
    val text: String,
    val attachmentName: String? = null,
    val attachmentMimeType: String? = null,
    val isStreaming: Boolean = false,
    val isError: Boolean = false,
    val timestampMs: Long = System.currentTimeMillis()
)
