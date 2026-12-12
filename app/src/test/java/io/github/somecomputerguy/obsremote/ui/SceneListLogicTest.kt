package io.github.somecomputerguy.obsremote.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SceneListLogicTest {

    private val scenes = listOf("A", "B", "C", "D")

    @Test
    fun moveDownSwapsWithNext() {
        assertEquals(listOf("A", "C", "B", "D"), moveScene(scenes, 1, 2))
    }

    @Test
    fun moveUpSwapsWithPrevious() {
        assertEquals(listOf("A", "C", "B", "D"), moveScene(scenes, 2, 1))
    }

    @Test
    fun moveToFront() {
        assertEquals(listOf("D", "A", "B", "C"), moveScene(scenes, 3, 0))
    }

    @Test
    fun moveToEnd() {
        assertEquals(listOf("B", "C", "D", "A"), moveScene(scenes, 0, 3))
    }

    @Test
    fun sameIndexReturnsUnchangedCopy() {
        val result = moveScene(scenes, 2, 2)
        assertEquals(scenes, result)
        assertNotSame(scenes, result)
    }

    @Test
    fun fromBelowZeroIsClampedToFront() {
        assertEquals(listOf("B", "C", "A", "D"), moveScene(scenes, -5, 2))
    }

    @Test
    fun toBeyondSizeIsClampedToEnd() {
        assertEquals(listOf("B", "C", "D", "A"), moveScene(scenes, 0, 99))
    }

    @Test
    fun toBelowZeroIsClampedToFront() {
        assertEquals(listOf("C", "A", "B", "D"), moveScene(scenes, 2, -1))
    }

    @Test
    fun fromBeyondSizeIsClampedToEnd() {
        assertEquals(listOf("D", "A", "B", "C"), moveScene(scenes, 99, 0))
    }

    @Test
    fun emptyListStaysEmpty() {
        assertEquals(emptyList<String>(), moveScene(emptyList(), 0, 0))
        assertEquals(emptyList<String>(), moveScene(emptyList(), 5, 9))
    }

    @Test
    fun singleElementListStaysUnchanged() {
        assertEquals(listOf("A"), moveScene(listOf("A"), 0, 0))
        assertEquals(listOf("A"), moveScene(listOf("A"), -1, 5))
    }

    @Test
    fun inputListIsNotMutated() {
        val input = mutableListOf("A", "B", "C", "D")
        moveScene(input, 0, 3)
        moveScene(input, 3, 0)
        moveScene(input, 1, 1)
        assertEquals(listOf("A", "B", "C", "D"), input)
    }

    @Test
    fun dragRemainderClampedToHalfRow() {
        assertEquals(0f, clampDragRemainder(0f, 100f), 0.001f)
        assertEquals(30f, clampDragRemainder(30f, 100f), 0.001f)
        assertEquals(-30f, clampDragRemainder(-30f, 100f), 0.001f)
        assertEquals(50f, clampDragRemainder(50f, 100f), 0.001f)
        assertEquals(-50f, clampDragRemainder(-50f, 100f), 0.001f)
        assertEquals(50f, clampDragRemainder(500f, 100f), 0.001f)
        assertEquals(-50f, clampDragRemainder(-500f, 100f), 0.001f)
        assertEquals(0f, clampDragRemainder(500f, 0f), 0.001f)
        assertEquals(0f, clampDragRemainder(-500f, 0f), 0.001f)
        assertEquals(0f, clampDragRemainder(500f, -100f), 0.001f)
    }

    @Test
    fun holdCommitsOnlyWhenPointerStillValid() {
        assertTrue(canCommitHold(secondFingerDown = false, withinSlop = true, scrollInProgress = false, dragging = false, alreadyCommitted = false))
        assertFalse(canCommitHold(secondFingerDown = true, withinSlop = true, scrollInProgress = false, dragging = false, alreadyCommitted = false))
        assertFalse(canCommitHold(secondFingerDown = false, withinSlop = false, scrollInProgress = false, dragging = false, alreadyCommitted = false))
        assertFalse(canCommitHold(secondFingerDown = false, withinSlop = true, scrollInProgress = true, dragging = false, alreadyCommitted = false))
        assertFalse(canCommitHold(secondFingerDown = false, withinSlop = true, scrollInProgress = false, dragging = true, alreadyCommitted = false))
        assertFalse(canCommitHold(secondFingerDown = false, withinSlop = true, scrollInProgress = false, dragging = false, alreadyCommitted = true))
    }
}
