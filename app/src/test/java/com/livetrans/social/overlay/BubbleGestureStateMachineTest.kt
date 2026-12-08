package com.livetrans.social.overlay

import org.junit.Assert.assertEquals
import org.junit.Test

class BubbleGestureStateMachineTest {

    @Test
    fun `tapping menu dots while fan menu is open and ACTION_OUTSIDE fires on down consumes dismissal without reopening`() {
        val stateMachine = BubbleGestureStateMachine(sameGestureOutsideWindowMs = 80L)

        // User touches "•••" while menu is open -> Android dispatches ACTION_OUTSIDE on down
        stateMachine.onMenuDismissedByOutsideTouch(nowMs = 1_000L)
        stateMachine.onBubbleTouchDown(nowMs = 1_004L, isMenuCurrentlyOpen = false)

        val action = stateMachine.onBubbleTapUp(tappedMenuZone = true, isMenuCurrentlyOpen = false)
        assertEquals(BubbleTapAction.CONSUME_MENU_DISMISSAL, action)
    }

    @Test
    fun `tapping upper bubble while fan menu is open and ACTION_OUTSIDE fires on down consumes dismissal without toggling live`() {
        val stateMachine = BubbleGestureStateMachine(sameGestureOutsideWindowMs = 80L)

        // User touches upper bubble while menu is open -> ACTION_OUTSIDE closes menu before ACTION_UP
        stateMachine.onMenuDismissedByOutsideTouch(nowMs = 2_000L)
        stateMachine.onBubbleTouchDown(nowMs = 2_005L, isMenuCurrentlyOpen = false)

        val action = stateMachine.onBubbleTapUp(tappedMenuZone = false, isMenuCurrentlyOpen = false)
        assertEquals(BubbleTapAction.CONSUME_MENU_DISMISSAL, action)
    }

    @Test
    fun `tapping bubble when ACTION_DOWN arrives before ACTION_OUTSIDE still consumes dismissal cleanly`() {
        val stateMachine = BubbleGestureStateMachine(sameGestureOutsideWindowMs = 80L)

        stateMachine.onBubbleTouchDown(nowMs = 3_000L, isMenuCurrentlyOpen = true)
        stateMachine.onMenuDismissedByOutsideTouch(nowMs = 3_003L)

        val actionUpper = stateMachine.onBubbleTapUp(tappedMenuZone = false, isMenuCurrentlyOpen = false)
        assertEquals(BubbleTapAction.CONSUME_MENU_DISMISSAL, actionUpper)

        // Repeat for "•••" zone
        stateMachine.onBubbleTouchDown(nowMs = 4_000L, isMenuCurrentlyOpen = true)
        stateMachine.onMenuDismissedByOutsideTouch(nowMs = 4_003L)

        val actionMenuZone = stateMachine.onBubbleTapUp(tappedMenuZone = true, isMenuCurrentlyOpen = false)
        assertEquals(BubbleTapAction.CONSUME_MENU_DISMISSAL, actionMenuZone)
    }

    @Test
    fun `tapping bubble after earlier external ACTION_OUTSIDE dismissal performs normal toggle or menu open`() {
        val stateMachine = BubbleGestureStateMachine(sameGestureOutsideWindowMs = 80L)

        // User tapped elsewhere on screen to close menu 300ms ago
        stateMachine.onMenuDismissedByOutsideTouch(nowMs = 5_000L)

        stateMachine.onBubbleTouchDown(nowMs = 5_300L, isMenuCurrentlyOpen = false)
        assertEquals(
            BubbleTapAction.TOGGLE_LIVE,
            stateMachine.onBubbleTapUp(tappedMenuZone = false, isMenuCurrentlyOpen = false)
        )

        stateMachine.onBubbleTouchDown(nowMs = 6_000L, isMenuCurrentlyOpen = false)
        assertEquals(
            BubbleTapAction.TOGGLE_FAN_MENU,
            stateMachine.onBubbleTapUp(tappedMenuZone = true, isMenuCurrentlyOpen = false)
        )
    }

    @Test
    fun `dragging or canceling resets pending menu dismissal suppression for next gesture`() {
        val stateMachine = BubbleGestureStateMachine(sameGestureOutsideWindowMs = 80L)

        stateMachine.onMenuDismissedByOutsideTouch(nowMs = 7_000L)
        stateMachine.onBubbleTouchDown(nowMs = 7_005L, isMenuCurrentlyOpen = false)
        stateMachine.onBubbleDragOrCancel()

        stateMachine.onBubbleTouchDown(nowMs = 7_200L, isMenuCurrentlyOpen = false)
        assertEquals(
            BubbleTapAction.TOGGLE_LIVE,
            stateMachine.onBubbleTapUp(tappedMenuZone = false, isMenuCurrentlyOpen = false)
        )
    }
}
