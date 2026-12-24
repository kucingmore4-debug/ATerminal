package lauz.dev.data.acp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentCatalogTest {

    @Test
    fun builtinsCoverKnownAgents() {
        val ids = AgentCatalog.builtins().map { it.id }
        assertEquals(
            listOf("opencode", "claude", "codex", "kiro", "copilot", "antigravity"),
            ids
        )
    }

    @Test
    fun installScriptsHaveStageMarkers() {
        for (agent in AgentCatalog.builtins()) {
            assertTrue(agent.id, agent.installScript.contains("==STAGE:BASE=="))
            assertTrue(agent.id, agent.installScript.contains("==STAGE:VERIFY=="))
            assertTrue(agent.id, agent.acpCommand.isNotEmpty())
        }
    }

    @Test
    fun basePackagesCheckedWithTypeP() {
        // Regression: wrapper functions made `command -v` always succeed,
        // so unzip was never installed on a fresh rootfs (Kiro failure).
        for (agent in AgentCatalog.builtins()) {
            assertTrue(agent.id, agent.installScript.contains("type -P"))
            assertTrue(agent.id, agent.installScript.contains("unzip:unzip"))
        }
    }

    @Test
    fun quietScriptSilencesInstallers() {
        assertTrue(AgentCatalog.QUIET.contains("npm_config_progress=false"))
        assertTrue(AgentCatalog.QUIET.contains("export -f curl"))
        assertTrue(AgentCatalog.QUIET.contains("export -f unzip"))
    }
}
