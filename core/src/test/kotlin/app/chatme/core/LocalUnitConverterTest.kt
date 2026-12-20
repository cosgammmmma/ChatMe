package app.chatme.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class LocalUnitConverterTest {
    @Test fun convertsVolumeTimeSpeedAndAliases() {
        assertEquals("1000 毫升", LocalUnitConverter.prepare("1", "升", "毫升").result)
        assertEquals("1000 升", LocalUnitConverter.prepare("1", "立方米", "升").result)
        assertEquals("3.785411784 升", LocalUnitConverter.prepare("1", "美制加仑", "升").result)
        assertEquals("3600 秒", LocalUnitConverter.prepare("1", "小时", "秒").result)
        assertEquals("1440 分钟", LocalUnitConverter.prepare("1", "天", "分钟").result)
        assertEquals("36 千米/时", LocalUnitConverter.prepare("10", "米/秒", "千米/时").result)
        assertEquals("10 米/秒", LocalUnitConverter.prepare("36", "km/h", "m/s").result)
        assertEquals("5000 米", LocalUnitConverter.prepare("5", "公里", "m").result)
        assertEquals("500 克", LocalUnitConverter.prepare("1", "斤", "g").result)
        assertEquals("32 华氏度", LocalUnitConverter.prepare("0", "℃", "℉").result)
    }

    @Test fun rejectsUnsupportedAndCrossCategoryConversions() {
        assertFailsWith<IllegalArgumentException> { LocalUnitConverter.prepare("1", "升", "千克") }
        assertFailsWith<IllegalArgumentException> { LocalUnitConverter.prepare("1", "小时", "米") }
        assertFailsWith<IllegalArgumentException> { LocalUnitConverter.prepare("1", "光年", "米") }
        assertFailsWith<IllegalArgumentException> { LocalUnitConverter.prepare("-274", "℃", "开尔文") }
    }
}
