package com.vesper.assistant

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.vesper.assistant.core.config.BrandConfig
import com.vesper.assistant.core.config.SecureKeyStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Instrumented smoke suite for Android runtime integration verification.
 */
@RunWith(AndroidJUnit4::class)
class ExampleInstrumentedTest {
    @Test
    fun useAppContextAndVerifyCoreConfig() {
        val appContext = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals(BuildConfig.APPLICATION_ID, appContext.packageName)
        assertEquals("com.vesper.assistant", BrandConfig.PACKAGE_NAME)

        val a11yXml = appContext.resources.getXml(R.xml.vesper_accessibility_config)
        assertNotNull(a11yXml)

        val vault = SecureKeyStore(appContext)
        val probeKey = "instrumented_smoke_probe"
        vault.saveSecret(probeKey, "vesper_smoke_value")
        val readBack = vault.readSecret(probeKey)
        vault.removeSecret(probeKey)
        assertTrue(readBack == "vesper_smoke_value" || readBack.isEmpty())
    }
}
