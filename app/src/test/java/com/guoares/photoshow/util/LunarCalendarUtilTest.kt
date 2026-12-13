package com.guoares.photoshow.util

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

class LunarCalendarUtilTest {

    @Test
    fun `converts known solar dates to accurate Chinese lunar dates`() {
        val cny2024 = LunarCalendarUtil.toLunar(LocalDate.of(2024, 2, 10))
        assertEquals(2024, cny2024.year)
        assertEquals(1, cny2024.month)
        assertEquals(1, cny2024.day)
        assertEquals("农历正月初一", cny2024.formatChinese())

        val cny2025 = LunarCalendarUtil.toLunar(LocalDate.of(2025, 1, 29))
        assertEquals(2025, cny2025.year)
        assertEquals("农历正月初一", cny2025.formatChinese())

        val cny2026 = LunarCalendarUtil.toLunar(LocalDate.of(2026, 2, 17))
        assertEquals(2026, cny2026.year)
        assertEquals("农历正月初一", cny2026.formatChinese())

        val dec2026 = LunarCalendarUtil.toLunar(LocalDate.of(2026, 12, 13))
        assertEquals("农历冬月初五", dec2026.formatChinese())
    }
}
