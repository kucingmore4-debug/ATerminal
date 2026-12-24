package lauz.dev.ui.agents

import lauz.dev.core.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomProviderTest {

    @Test
    fun readsV2Providers() {
        val config = Json.parseObject(
            """{"providers":{"mine":{"settings":{"baseURL":"https://api.example.com/v1"}}}}"""
        )
        val providers = customProviders(config)
        assertEquals(setOf("mine"), providers.keys)
        assertEquals("https://api.example.com/v1", providerBaseUrl(providers.getValue("mine")))
    }

    @Test
    fun readsV1ProviderAndOptions() {
        val config = Json.parseObject(
            """{"provider":{"old":{"options":{"baseURL":"https://old.example.com"}}}}"""
        )
        val providers = customProviders(config)
        assertEquals("https://old.example.com", providerBaseUrl(providers.getValue("old")))
    }

    @Test
    fun nullConfigHasNoProviders() {
        assertTrue(customProviders(null).isEmpty())
    }

    @Test
    fun deepCopyIsIndependent() {
        val original = Json.parseObject("""{"a":{"b":1}}""")
        @Suppress("UNCHECKED_CAST")
        val copy = deepCopyJson(original) as MutableMap<String, Any?>
        @Suppress("UNCHECKED_CAST")
        (copy["a"] as MutableMap<String, Any?>)["b"] = 2L
        assertEquals(1L, Json.num(Json.obj(original, "a"), "b", -1))
    }
}
