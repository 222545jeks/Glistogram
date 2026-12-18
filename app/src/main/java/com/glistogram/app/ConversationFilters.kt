package com.glistogram.app

/**
 * Returns whether a conversation belongs in the selected chat-list filter.
 * Unknown filter labels intentionally fall back to showing every conversation.
 */
internal fun matchesConversationFilter(kind: String, filter: String): Boolean = when (filter) {
    "Личные" -> kind == "direct"
    "Группы" -> kind == "group"
    "Каналы" -> kind == "channel"
    else -> true
}
