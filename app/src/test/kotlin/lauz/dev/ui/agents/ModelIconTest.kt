package lauz.dev.ui.agents

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelIconTest {

    @Test
    fun lastSegmentWinsOverGateway() {
        assertEquals("liquid", modelIconCandidates("openrouter/liquid/lfm-3").first())
    }

    @Test
    fun glmMapsToZai() {
        assertEquals("zai", modelIconCandidates("glm-4.6").first())
    }

    @Test
    fun museMapsToMuseIcon() {
        assertEquals("muse", modelIconCandidates("muse-spark").first())
    }

    @Test
    fun unknownModelHasNoCandidates() {
        assertTrue(modelIconCandidates("openrouter/particle-ai/particle-1").isEmpty())
        assertTrue(modelIconCandidates(null).isEmpty())
        assertTrue(modelIconCandidates("").isEmpty())
    }

    @Test
    fun gatewayAutoModelKeepsGatewayIcon() {
        assertEquals("openrouter", modelIconCandidates("openrouter/auto").first())
    }
}
