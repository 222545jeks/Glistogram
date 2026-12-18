package com.glistogram.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationFiltersTest {
    @Test fun allFilterIncludesEveryConversationKind() {
        assertTrue(matchesConversationFilter("direct", "Все"))
        assertTrue(matchesConversationFilter("group", "Все"))
        assertTrue(matchesConversationFilter("channel", "Все"))
    }

    @Test fun personalFilterOnlyIncludesDirectChats() {
        assertTrue(matchesConversationFilter("direct", "Личные"))
        assertFalse(matchesConversationFilter("group", "Личные"))
        assertFalse(matchesConversationFilter("channel", "Личные"))
    }

    @Test fun groupFilterOnlyIncludesGroups() {
        assertTrue(matchesConversationFilter("group", "Группы"))
        assertFalse(matchesConversationFilter("direct", "Группы"))
        assertFalse(matchesConversationFilter("channel", "Группы"))
    }

    @Test fun channelFilterOnlyIncludesChannels() {
        assertTrue(matchesConversationFilter("channel", "Каналы"))
        assertFalse(matchesConversationFilter("direct", "Каналы"))
        assertFalse(matchesConversationFilter("group", "Каналы"))
    }

    @Test fun unknownFilterSafelyFallsBackToAll() {
        assertTrue(matchesConversationFilter("direct", "Неизвестно"))
        assertTrue(matchesConversationFilter("group", "Неизвестно"))
        assertTrue(matchesConversationFilter("channel", "Неизвестно"))
    }
}
