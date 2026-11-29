package com.aliceincradle.launcher.capability

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CapabilityRegistryTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeModule(
        override val id: String,
        override val priority: Int,
        override val capabilityType: String = CapabilityType.CAPTURE_ENGINE,
        var available: Boolean = true,
        var failRegister: Boolean = false,
        var failUnregister: Boolean = false
    ) : RuntimeModule {
        override val displayName: String = id
        override val description: String = ""
        var registered = 0
        var unregistered = 0
        override fun isAvailable(): Boolean = available
        override fun register() {
            if (failRegister) throw IllegalStateException("boom")
            registered++
        }
        override fun unregister() {
            unregistered++
            if (failUnregister) throw IllegalStateException("boom")
        }
    }

    @Test
    fun resolvePicksHighestPriorityAndDegradesOnUnregister() {
        val registry = CapabilityRegistry()
        val low = FakeModule("relay", 0)
        val high = FakeModule("gecko", 100)
        registry.register(low)
        registry.register(high)
        assertSame(high, registry.resolve(CapabilityType.CAPTURE_ENGINE))

        assertTrue(registry.unregister("gecko"))
        assertEquals(1, high.unregistered)
        assertSame(low, registry.resolve(CapabilityType.CAPTURE_ENGINE))
        assertFalse(registry.unregister("gecko"))
        assertEquals(listOf("relay"), registry.statuses.value.map { it.id })
    }

    @Test
    fun disabledAndUnavailableModulesAreSkippedAndPersisted() {
        val file = File(tempFolder.root, "disabled.txt")
        val registry = CapabilityRegistry(FileDisabledModuleStore(file))
        val low = FakeModule("relay", 0)
        val high = FakeModule("gecko", 100)
        registry.register(low)
        registry.register(high)

        registry.setEnabled("gecko", false)
        assertSame(low, registry.resolve(CapabilityType.CAPTURE_ENGINE))
        assertFalse(registry.statuses.value.first { it.id == "gecko" }.enabled)

        val reloaded = CapabilityRegistry(FileDisabledModuleStore(file))
        assertFalse(reloaded.isEnabled("gecko"))

        registry.setEnabled("gecko", true)
        high.available = false
        assertSame(low, registry.resolve(CapabilityType.CAPTURE_ENGINE))
        low.available = false
        assertNull(registry.resolve(CapabilityType.CAPTURE_ENGINE))
    }

    @Test
    fun failingRegisterIsIsolatedAndReplacementUnregistersPrevious() {
        val registry = CapabilityRegistry()
        assertFalse(registry.register(FakeModule("bad", 1, failRegister = true)))
        assertTrue(registry.statuses.value.isEmpty())

        val first = FakeModule("m", 1, failUnregister = true)
        registry.register(first)
        val second = FakeModule("m", 2)
        assertTrue(registry.register(second))
        assertEquals(1, first.unregistered)
        assertSame(second, registry.get("m"))
        assertTrue(registry.unregister("m"))
    }

    @Test
    fun resolveIsScopedByCapabilityType() {
        val registry = CapabilityRegistry()
        registry.register(FakeModule("src", 1, capabilityType = CapabilityType.COMPONENT_SOURCE))
        assertNull(registry.resolve(CapabilityType.CAPTURE_ENGINE))
        assertEquals("src", registry.resolve(CapabilityType.COMPONENT_SOURCE)?.id)
    }
}
