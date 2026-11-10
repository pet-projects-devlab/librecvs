package homelab

import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.openapi.extensions.PluginDescriptor
import com.intellij.openapi.extensions.PluginId
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * Capability vcs-registration: the plugin as the IDE loaded it.
 */
@TestApplication
class VcsRegistrationTest {

    @Test
    @DisplayName("Plugin is loaded with its identity")
    fun pluginIsLoadedWithItsIdentity() {
        val plugin = loadedPlugin()

        assertEquals("librecvs", plugin.pluginId.idString)
        assertEquals("LibreCVS", plugin.name)
        assertEquals("Home Laboratory", plugin.vendor)
    }

    @Test
    @DisplayName("Compatibility starts at build 262 and has no upper bound")
    fun compatibilityStartsAtBuild262AndHasNoUpperBound() {
        val plugin = loadedPlugin()

        assertEquals("262", plugin.sinceBuild)
        assertNull(plugin.untilBuild)
    }

    private fun loadedPlugin(): PluginDescriptor =
        checkNotNull(PluginManagerCore.getPlugin(PluginId.getId("librecvs"))) {
            "the IDE did not load plugin librecvs"
        }
}
