package com.example.math

import com.example.model.EditParams

/**
 * Undo/Redo stack storing up to `maxStates` (default 100) EditParams states.
 * Supports gesture coalescing via `commit(newState, coalesceKey)`.
 */
class UndoHistory(
    initial: EditParams,
    private val maxStates: Int = 100
) {
    private val undoStack = ArrayDeque<EditParams>().apply { addLast(initial) }
    private val redoStack = ArrayDeque<EditParams>()
    private var lastCoalesceKey: String? = null

    val current: EditParams
        get() = undoStack.last()

    val canUndo: Boolean
        get() = undoStack.size > 1

    val canRedo: Boolean
        get() = redoStack.isNotEmpty()

    val undoCount: Int
        get() = (undoStack.size - 1).coerceAtLeast(0)

    val redoCount: Int
        get() = redoStack.size

    fun reset(initial: EditParams) {
        undoStack.clear()
        redoStack.clear()
        undoStack.addLast(initial)
        lastCoalesceKey = null
    }

    /**
     * Records a new committed state. If `coalesceKey != null` and matches the immediately preceding
     * commit's key (e.g. repeated button taps on the same adjustment or live preview before release),
     * replaces the top state without growing the stack; otherwise pushes a new state.
     */
    fun push(state: EditParams, coalesceKey: String? = null) {
        if (state == current) return
        redoStack.clear()
        if (coalesceKey != null && coalesceKey == lastCoalesceKey && undoStack.size > 1) {
            undoStack.removeLast()
            if (state != undoStack.last()) {
                undoStack.addLast(state)
            } else {
                lastCoalesceKey = null
            }
        } else {
            undoStack.addLast(state)
            while (undoStack.size > maxStates) {
                undoStack.removeFirst()
            }
            lastCoalesceKey = coalesceKey
        }
    }

    /**
     * Breaks coalescing so the next push always creates a distinct undo step.
     */
    fun endCoalescing() {
        lastCoalesceKey = null
    }

    fun undo(): EditParams? {
        if (!canUndo) return null
        val popped = undoStack.removeLast()
        redoStack.addLast(popped)
        lastCoalesceKey = null
        return current
    }

    fun redo(): EditParams? {
        if (!canRedo) return null
        val restored = redoStack.removeLast()
        undoStack.addLast(restored)
        lastCoalesceKey = null
        return current
    }
}
