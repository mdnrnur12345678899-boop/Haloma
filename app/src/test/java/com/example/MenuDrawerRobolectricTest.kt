package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.example.data.AppProxyEngine
import com.example.service.ExternalNumberAllocator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MenuDrawerRobolectricTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun `clicking Menu button opens drawer and Check 2x system remains intact`() {
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("btn_menu").assertIsDisplayed().performClick()
        composeRule.mainClock.advanceTimeBy(600L)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("menu_check_toggle").assertIsDisplayed()
        composeRule.onNodeWithTag("menu_proxy_card").assertIsDisplayed()

        val ctx = composeRule.activity.applicationContext
        val initialCheck = ExternalNumberAllocator.isCheckEnabled(ctx)
        composeRule.onNodeWithTag("menu_check_toggle").performClick()
        composeRule.mainClock.advanceTimeBy(400L)
        composeRule.waitForIdle()
        assertEquals(!initialCheck, ExternalNumberAllocator.isCheckEnabled(ctx))

        if (initialCheck) {
            composeRule.onNodeWithTag("btn_menu").performClick()
            composeRule.mainClock.advanceTimeBy(600L)
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("menu_check_toggle").performClick()
            composeRule.mainClock.advanceTimeBy(400L)
            composeRule.waitForIdle()
            assertTrue(ExternalNumberAllocator.isCheckEnabled(ctx))
        }

        AppProxyEngine.setProxyForCheckOnly(ctx, true)
        assertTrue(AppProxyEngine.runtimeState.value.proxyForCheckOnly)
        AppProxyEngine.setProxyForCheckOnly(ctx, false)
        assertFalse(AppProxyEngine.runtimeState.value.proxyForCheckOnly)
    }
}
