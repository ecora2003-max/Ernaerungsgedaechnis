package de.ernaehrung.demo

import android.os.Build
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Api37EspressoProbe {
    @Test fun idlesOnDisposableEmulator() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val subject = "de.ernaehrung.demo.localrunner.ui"
        assertEquals(37, Build.VERSION.SDK_INT)
        assertTrue("Only run this diagnostic on an Android emulator", Build.HARDWARE in setOf("ranchu", "goldfish"))
        assertEquals(subject, instrumentation.targetContext.packageName)
        assertEquals("$subject.test", instrumentation.context.packageName)

        Espresso.onIdle()
    }
}
