package com.tunesinging.app

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class UiSmokeTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun screensOpenWithoutCrashing() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        File(ctx.filesDir, "session").deleteRecursively()
        ctx.getSharedPreferences("session", 0).edit().clear().commit()
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.onNodeWithText("Musik pengiring").assertExists()
            compose.onNodeWithText("Rekam suara").assertExists()
            compose.onNodeWithText("Pilih musik").assertExists()
            compose.onNodeWithText("Cari lirik").assertExists()
            compose.onNodeWithText("Studio").performClick()
            compose.onNodeWithText("Rekam atau impor suara dulu di tab Rekam.").assertExists()
            compose.onNodeWithText("Hasil").performClick()
            compose.onNodeWithText("Rekam").performClick()
            compose.onNodeWithText("Dengar suara sendiri").assertExists()
        }
    }
}
