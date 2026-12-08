package com.livetrans.social.ui

import android.content.Intent
import com.livetrans.social.MainActivity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MainActivityIntentGuardTest {

    @Test
    fun `shouldHandleInitialIntent returns true only for fresh launch not from Recents history`() {
        assertTrue(
            MainActivity.shouldHandleInitialIntent(
                savedInstanceStatePresent = false,
                intentFlags = 0
            )
        )
        assertTrue(
            MainActivity.shouldHandleInitialIntent(
                savedInstanceStatePresent = false,
                intentFlags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        )
    }

    @Test
    fun `shouldHandleInitialIntent returns false on recreation or Recents launch`() {
        assertFalse(
            MainActivity.shouldHandleInitialIntent(
                savedInstanceStatePresent = true,
                intentFlags = 0
            )
        )
        assertFalse(
            MainActivity.shouldHandleInitialIntent(
                savedInstanceStatePresent = false,
                intentFlags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY
            )
        )
        assertFalse(
            MainActivity.shouldHandleInitialIntent(
                savedInstanceStatePresent = true,
                intentFlags = Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY
            )
        )
    }
}
