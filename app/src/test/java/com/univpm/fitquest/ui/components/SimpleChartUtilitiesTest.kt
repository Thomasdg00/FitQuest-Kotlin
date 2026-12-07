package com.univpm.fitquest.ui.components

import com.univpm.fitquest.util.FormatUtils
import org.junit.Assert.assertEquals
import org.junit.Test

class SimpleChartUtilitiesTest {
    @Test
    fun chartAxisTicksSpanRangeLinearly() {
        assertEquals(
            listOf(0.0, 5.0, 10.0),
            buildChartAxisTicks(minValue = 0.0, maxValue = 10.0, tickCount = 3),
        )
    }

    @Test
    fun chartAxisTicksExpandFlatDataAroundSingleValue() {
        assertEquals(
            listOf(10.0, 11.0, 12.0),
            buildChartAxisTicks(minValue = 11.0, maxValue = 11.0, tickCount = 3),
        )
    }

    @Test
    fun chartLabelsUseItalianFormatting() {
        assertEquals("4,5", FormatUtils.formatOneDecimal(4.5))
        assertEquals("5:30", formatChartPace(5.5))
        assertEquals("123", FormatUtils.formatWholeNumber(123.4))
    }
}
