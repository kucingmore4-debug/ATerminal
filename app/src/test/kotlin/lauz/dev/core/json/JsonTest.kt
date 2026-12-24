package lauz.dev.core.json

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JsonTest {

    @Test
    fun parseObjectReadsNestedValues() {
        val obj = Json.parseObject(
            """{"name":"opencode","count":3,"ok":true,"items":[1,"x",null]}"""
        )
        assertEquals("opencode", Json.str(obj, "name"))
        assertEquals(3L, Json.num(obj, "count", -1))
        assertTrue(Json.bool(obj, "ok", false))
        assertEquals(3, Json.arr(obj, "items")?.size)
    }

    @Test
    fun stringifyRoundTrips() {
        val value = Json.map(
            "a", 1L,
            "b", Json.list("x", true, null),
            "c", Json.map("nested", "value")
        )
        val parsed = Json.parseObject(Json.stringify(value))
        assertEquals(1L, Json.num(parsed, "a", -1))
        assertEquals("value", Json.str(Json.obj(parsed, "c"), "nested"))
    }

    @Test
    fun missingKeysUseFallbacks() {
        val obj = Json.parseObject("{}")
        assertNull(Json.str(obj, "missing"))
        assertEquals("fallback", Json.str(obj, "missing", "fallback"))
        assertEquals(42L, Json.num(obj, "missing", 42))
    }

    @Test
    fun escapesSurviveRoundTrip() {
        val original = "quote \" backslash \\ newline \n tab \t"
        val parsed = Json.parse(Json.stringify(original))
        assertEquals(original, parsed)
    }
}
