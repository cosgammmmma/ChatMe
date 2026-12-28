package app.chatme.net

import app.chatme.core.Json
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class UnitConverterTest {
    private val catalogTools = app.chatme.testCapabilities().tools
    private val units = catalogTools.select(setOf("local.units"))

    private fun parse(args: String) = units.parse("u1", "convert_units", Json.parse(args) as Json.Obj)
    private fun call(value: String, from: String, to: String) =
        parse("""{"value":"$value","from":"$from","to":"$to"}""")

    @Test fun independentSelectionAndApproval(): Unit = runBlocking {
        assertEquals(listOf("calculator", "local.units", "local.datetime", "local.checklist", "local.draft", "local.calendar_event", "web.fetch"), catalogTools.definitions.map { it.id })
        assertEquals("convert_units", units.definitions.single().name)
        val args = Json.parse("""{"value":"1","from":"米","to":"厘米"}""") as Json.Obj
        for (ids in listOf(emptySet(), setOf("calculator"))) {
            assertThrows(IllegalArgumentException::class.java) { catalogTools.select(ids).parse("u", "convert_units", args) }
        }
        val pending = call("001.00", "米", "厘米")
        assertEquals("001.00 米 → 厘米", pending.preview)
        assertThrows(IllegalStateException::class.java) { runBlocking { pending.execute(false) } }
        val approved = catalogTools.parse("u", "convert_units", args)
        assertEquals("100 厘米", approved.execute(true).value)
        assertThrows(IllegalStateException::class.java) { runBlocking { approved.execute(true) } }
    }

    @Test fun exactEquivalencesBothWays() = runBlocking {
        for (pair in listOf(
            "10 毫米 1 厘米", "100 厘米 1 米", "1 千米 1000 米", "1 英寸 2.54 厘米",
            "1 英尺 12 英寸", "1 码 3 英尺", "1 英里 1760 码",
            "100 平方毫米 1 平方厘米", "10000 平方厘米 1 平方米", "1 平方千米 100 公顷",
            "1 公顷 15 市亩", "3 市亩 2000 平方米", "1 平方英尺 929.0304 平方厘米",
            "1000 毫克 1 克", "1000 克 1 千克", "1000 千克 1 公吨", "1 市斤 500 克",
            "1 磅 453.59237 克", "16 盎司 1 磅", "1 盎司 28.349523125 克",
            "-40 摄氏度 -40 华氏度", "0 摄氏度 32 华氏度", "212 华氏度 373.15 开尔文",
            "-273.15 摄氏度 0 开尔文", "-459.67 华氏度 0 开尔文",
        )) {
            val (a, from, b, to) = pair.split(' ')
            assertEquals(pair, "$b $to", call(a, from, to).execute(true).value)
            assertEquals(pair, "$a $from", call(b, to, from).execute(true).value)
        }
    }

    @Test fun precisionAndLimits() = runBlocking {
        assertEquals("666." + "6".repeat(30) + "7 平方米", call("1", "市亩", "平方米").execute(true).value)
        assertEquals("0.000000000000000000000001 平方千米", call("0.000000000001", "平方毫米", "平方千米").execute(true).value)
        assertEquals("9999999999999999999999999999 平方毫米",
            call("9999999999999999.999999999999", "平方千米", "平方毫米").execute(true).value)
        assertEquals("0 开尔文", call("-0.00", "开尔文", "开尔文").execute(true).value)
        assertEquals("0.0000000000014 华氏度", call("-17.777777777777", "摄氏度", "华氏度").execute(true).value)
    }

    @Test fun invalidInputsFailBeforeApproval() {
        for (value in listOf("", "NaN", "Infinity", "1e2", " 1", "1.", ".3", "1,2", "1".repeat(17), "0.0000000000001")) {
            assertThrows(IllegalArgumentException::class.java) { call(value, "米", "厘米") }
        }
        for ((value, unit) in mapOf("-273.150000000001" to "摄氏度", "-459.670000000001" to "华氏度", "-0.000000000001" to "开尔文")) {
            assertThrows(IllegalArgumentException::class.java) { call(value, unit, "开尔文") }
        }
        for ((from, to) in listOf("光年" to "米", "克" to "两", "米" to "平方米", "磅" to "英尺", "开尔文" to "克")) {
            assertThrows(IllegalArgumentException::class.java) { call("1", from, to) }
        }
        assertThrows(IllegalStateException::class.java) { parse("""{"value":1,"from":"米","to":"厘米"}""") }
        assertThrows(IllegalArgumentException::class.java) { parse("""{"value":"1","from":"米"}""") }
        assertThrows(IllegalArgumentException::class.java) { parse("""{"value":"1","from":"米","to":"米","x":1}""") }
    }
}
