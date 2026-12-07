package org.touhou.android

/**
 * On-screen controls, analog stick vector/reanchor math, hit-testing, and menu/button pulse
 * state for Touhou games. Geometry, vector math, dead-zone, and 8-way quantization delegate
 * directly to `RustCore` (`libtouhou_rust.so`).
 */
internal object TouchBoard {

    internal const val STICK_DEAD_ZONE_DP = 6f
    internal const val DEAD_ZONE_DP = 56f
    internal const val FULL_THROW_FRACTION = 0.06f
    internal const val CENTRE_DEAD_ZONE_DP = 2.5f
    internal const val REANCHOR_TOLERANCE = 1f / 1000f
    internal const val PAUSE_SCROLL_STEP_FRACTION = 0.075f
    internal const val PULSE_HOLD_MS = 50L
    internal const val PULSE_GAP_MS = 50L
    internal const val MIN_BUTTON_HOLD_MS = 50L
    internal const val MAX_QUEUED_PULSES = 6

    internal enum class Handedness { RIGHT, LEFT }

    internal enum class Direction(val keys: List<SdlKey>) {
        NONE(emptyList()),
        UP(listOf(SdlKey.KEYCODE_DPAD_UP)),
        DOWN(listOf(SdlKey.KEYCODE_DPAD_DOWN)),
        LEFT(listOf(SdlKey.KEYCODE_DPAD_LEFT)),
        RIGHT(listOf(SdlKey.KEYCODE_DPAD_RIGHT)),
        UP_LEFT(listOf(SdlKey.KEYCODE_DPAD_UP, SdlKey.KEYCODE_DPAD_LEFT)),
        UP_RIGHT(listOf(SdlKey.KEYCODE_DPAD_UP, SdlKey.KEYCODE_DPAD_RIGHT)),
        DOWN_LEFT(listOf(SdlKey.KEYCODE_DPAD_DOWN, SdlKey.KEYCODE_DPAD_LEFT)),
        DOWN_RIGHT(listOf(SdlKey.KEYCODE_DPAD_DOWN, SdlKey.KEYCODE_DPAD_RIGHT)),
    }

    internal class Control(
        val name: String,
        val label: String,
        val keys: List<SdlKey>,
        val column: Int,
        val row: Int,
        val columnSpan: Int = 1,
        val rowSpan: Int = 1,
        val isCornerButton: Boolean = false,
    )

    internal val defaultHandedness: Handedness = Handedness.LEFT

    internal val controls: List<Control> = listOf(
        Control("FOCUS", "Focus", listOf(SdlKey.KEYCODE_SHIFT_LEFT), column = 0, row = 0),
        Control("SHOOT", "Shoot", listOf(SdlKey.KEYCODE_Z, SdlKey.KEYCODE_S), column = 1, row = 0, columnSpan = 2),
        Control("BOMB", "Bomb", listOf(SdlKey.KEYCODE_X), column = 0, row = 1, columnSpan = 2),
        Control("AUTO", "Auto", listOf(SdlKey.KEYCODE_Z, SdlKey.KEYCODE_S), column = 2, row = 1),
        Control("PAUSE", "II", listOf(SdlKey.KEYCODE_ESCAPE), column = 0, row = 0, isCornerButton = true),
    )

    private fun controlIndex(control: Control): Int {
        val idx = controls.indexOf(control)
        return if (idx >= 0) idx else controls.indexOfFirst { it.name == control.name }.coerceAtLeast(0)
    }

    private fun handIndex(handedness: Handedness): Int =
        if (handedness == Handedness.RIGHT) 0 else 1

    internal fun control(name: String): Control = controls.first { it.name == name }

    internal fun activeControls(includeAutoShoot: Boolean = true): List<Control> =
        if (includeAutoShoot) controls else controls.filter { it.name != "AUTO" }

    internal fun keysFor(control: Control): List<SdlKey> = control.keys

    internal class AutoShoot {
        var engaged: Boolean = false
            private set

        fun toggle(): Boolean {
            engaged = !engaged
            return engaged
        }
    }

    internal class FocusLatch {
        var engaged: Boolean = false
            private set

        fun toggle(): Boolean {
            engaged = !engaged
            return engaged
        }

        fun reset() {
            engaged = false
        }
    }

    internal fun wantedKeys(
        held: Set<Control>,
        autoShoot: Boolean,
        focusLatched: Boolean = false,
    ): Set<SdlKey> {
        val keys = LinkedHashSet<SdlKey>()
        for (control in held) {
            if (control.name == "FOCUS") continue
            keys.addAll(control.keys)
        }
        if (autoShoot) keys.addAll(control("AUTO").keys)
        if (focusLatched) keys.addAll(control("FOCUS").keys)
        return keys
    }

    internal fun cluster(width: Float, height: Float, handedness: Handedness): FloatArray =
        RustCore.touchCluster(width, height, handIndex(handedness))

    internal fun rect(control: Control, width: Float, height: Float, handedness: Handedness): FloatArray =
        RustCore.touchRect(controlIndex(control), width, height, handIndex(handedness))

    internal fun hitTest(
        control: Control,
        x: Float,
        y: Float,
        width: Float,
        height: Float,
        handedness: Handedness,
    ): Boolean =
        RustCore.touchHitTest(controlIndex(control), x, y, width, height, handIndex(handedness))

    internal fun vectorOf(
        originX: Float,
        originY: Float,
        x: Float,
        y: Float,
        height: Float,
    ): FloatArray =
        RustCore.touchVectorOf(originX, originY, x, y, height)

    internal fun buttonAt(
        x: Float,
        y: Float,
        width: Float,
        height: Float,
        handedness: Handedness,
        includeAutoShoot: Boolean = true,
    ): Control? {
        val idx = RustCore.touchButtonAt(x, y, width, height, handIndex(handedness), includeAutoShoot)
        return controls.getOrNull(idx)
    }

    internal fun steersAt(
        x: Float,
        y: Float,
        width: Float,
        height: Float,
        handedness: Handedness,
        @Suppress("UNUSED_PARAMETER") held: Set<Control>,
        alreadySteering: Boolean = false,
        includeAutoShoot: Boolean = true,
    ): Boolean =
        RustCore.touchSteersAt(x, y, width, height, handIndex(handedness), alreadySteering, includeAutoShoot)

    internal fun inDeadZone(x: Float, y: Float, width: Float, height: Float, handedness: Handedness): Boolean =
        RustCore.touchInDeadZone(x, y, width, height, handIndex(handedness))

    internal fun directionOf(originX: Float, originY: Float, x: Float, y: Float, screenWidth: Float): Direction {
        val idx = RustCore.touchDirectionOf(originX, originY, x, y, screenWidth)
        return Direction.entries.getOrElse(idx) { Direction.NONE }
    }

    internal fun directionKeys(originX: Float, originY: Float, x: Float, y: Float, screenWidth: Float): List<SdlKey> =
        directionOf(originX, originY, x, y, screenWidth).keys

    internal class Stick(
        val pointerId: Int,
        val originX: Float,
        val originY: Float,
    )

    internal fun reanchor(
        originX: Float,
        originY: Float,
        x: Float,
        y: Float,
        height: Float,
    ): FloatArray? =
        RustCore.touchReanchor(originX, originY, x, y, height)

    internal fun fullThrowOf(height: Float): Float =
        RustCore.touchFullThrowOf(height)

    internal fun isActionButtonKey(key: SdlKey): Boolean =
        RustCore.touchIsActionButtonKey(key.androidKeyCode)

    internal class MenuScroller {
        private var activePointerId: Int? = null
        private var anchorX: Float = 0f
        private var anchorY: Float = 0f

        fun onMove(
            pointerId: Int,
            x: Float,
            y: Float,
            width: Float,
            height: Float,
            handedness: Handedness,
            suppressedPointerId: Int? = null,
            includeAutoShoot: Boolean = true,
        ): List<SdlKey> {
            if (pointerId == suppressedPointerId) return emptyList()
            if (activePointerId == null) {
                if (buttonAt(x, y, width, height, handedness, includeAutoShoot) != null) return emptyList()
                activePointerId = pointerId
                anchorX = x
                anchorY = y
                return emptyList()
            }
            if (activePointerId != pointerId) return emptyList()

            val step = maxOf(height * PAUSE_SCROLL_STEP_FRACTION, 1f)
            val emitted = ArrayList<SdlKey>(2)
            while (emitted.size < MAX_QUEUED_PULSES) {
                val dx = x - anchorX
                val dy = y - anchorY
                val absDx = kotlin.math.abs(dx)
                val absDy = kotlin.math.abs(dy)
                if (absDx < step && absDy < step) break

                if (absDx >= absDy) {
                    if (dx > 0f) {
                        emitted.add(SdlKey.KEYCODE_DPAD_RIGHT)
                        anchorX += step
                    } else {
                        emitted.add(SdlKey.KEYCODE_DPAD_LEFT)
                        anchorX -= step
                    }
                    if (absDy < step) anchorY = y
                } else {
                    if (dy > 0f) {
                        emitted.add(SdlKey.KEYCODE_DPAD_DOWN)
                        anchorY += step
                    } else {
                        emitted.add(SdlKey.KEYCODE_DPAD_UP)
                        anchorY -= step
                    }
                    if (absDx < step) anchorX = x
                }
            }
            if (emitted.size >= MAX_QUEUED_PULSES) {
                anchorX = x
                anchorY = y
            }
            return emitted
        }

        fun onRelease(pointerId: Int) {
            if (activePointerId == pointerId) activePointerId = null
        }

        fun clear() {
            activePointerId = null
        }
    }

    internal class KeyPulseQueue {
        private val pending = ArrayDeque<SdlKey>()
        private var active: SdlKey? = null
        private var activeUntilMs: Long = 0L
        private var cooldownUntilMs: Long = 0L

        fun enqueue(key: SdlKey, nowMs: Long) {
            advance(nowMs)
            val opposite = oppositeOf(key)
            if (opposite != null && pending.isNotEmpty()) {
                pending.removeAll { it == opposite }
            }
            if (active == null && nowMs >= cooldownUntilMs && pending.isEmpty()) {
                active = key
                activeUntilMs = nowMs + PULSE_HOLD_MS
                return
            }
            if (pending.size < MAX_QUEUED_PULSES) {
                pending.addLast(key)
            }
        }

        private fun oppositeOf(key: SdlKey): SdlKey? = when (key) {
            SdlKey.KEYCODE_DPAD_LEFT -> SdlKey.KEYCODE_DPAD_RIGHT
            SdlKey.KEYCODE_DPAD_RIGHT -> SdlKey.KEYCODE_DPAD_LEFT
            SdlKey.KEYCODE_DPAD_UP -> SdlKey.KEYCODE_DPAD_DOWN
            SdlKey.KEYCODE_DPAD_DOWN -> SdlKey.KEYCODE_DPAD_UP
            else -> null
        }

        fun activeKey(nowMs: Long): SdlKey? {
            advance(nowMs)
            return active
        }

        fun nextDeadlineMs(nowMs: Long): Long? {
            advance(nowMs)
            return when {
                active != null -> activeUntilMs
                pending.isNotEmpty() -> cooldownUntilMs
                else -> null
            }
        }

        fun clear() {
            pending.clear()
            active = null
            activeUntilMs = 0L
            cooldownUntilMs = 0L
        }

        private fun advance(nowMs: Long) {
            if (active != null && nowMs >= activeUntilMs) {
                active = null
                cooldownUntilMs = nowMs + PULSE_GAP_MS
            }
            if (active == null && pending.isNotEmpty() && nowMs >= cooldownUntilMs) {
                active = pending.removeFirst()
                activeUntilMs = nowMs + PULSE_HOLD_MS
            }
        }
    }

    internal class MinHoldTracker {
        private val holdUntil = LinkedHashMap<SdlKey, Long>()

        fun notePressed(key: SdlKey, nowMs: Long) {
            holdUntil[key] = nowMs + MIN_BUTTON_HOLD_MS
        }

        fun activeKeys(nowMs: Long): Set<SdlKey> {
            val out = LinkedHashSet<SdlKey>()
            val it = holdUntil.entries.iterator()
            while (it.hasNext()) {
                val entry = it.next()
                if (nowMs < entry.value) {
                    out.add(entry.key)
                } else {
                    it.remove()
                }
            }
            return out
        }

        fun nextDeadlineMs(nowMs: Long): Long? {
            var earliest: Long? = null
            val it = holdUntil.entries.iterator()
            while (it.hasNext()) {
                val entry = it.next()
                if (nowMs >= entry.value) {
                    it.remove()
                } else if (earliest == null || entry.value < earliest) {
                    earliest = entry.value
                }
            }
            return earliest
        }

        fun clear() {
            holdUntil.clear()
        }
    }

    internal class Presses {
        private val byPointer = LinkedHashMap<Int, List<Control>>()
        private var stick: Stick? = null
        private val stickDirections = LinkedHashMap<Int, Direction>()
        private var suppressedPointerId: Int? = null

        fun move(
            pointerId: Int,
            x: Float,
            y: Float,
            width: Float,
            height: Float,
            handedness: Handedness,
            includeAutoShoot: Boolean = true,
        ): List<Control> {
            if (stick == null &&
                pointerId != suppressedPointerId &&
                steersAt(
                    x, y, width, height, handedness,
                    byPointer[pointerId].orEmpty().toSet(),
                    includeAutoShoot = includeAutoShoot,
                )
            ) {
                stick = Stick(pointerId, x, y)
            } else if (stick?.pointerId == pointerId) {
                val current = stick!!
                val moved = reanchor(current.originX, current.originY, x, y, height)
                if (moved != null) {
                    stick = Stick(pointerId, moved[0], moved[1])
                }
            }

            val hits = if (stick?.pointerId == pointerId) {
                emptyList()
            } else {
                activeControls(includeAutoShoot).filter { hitTest(it, x, y, width, height, handedness) }
            }
            if (hits.isEmpty()) {
                byPointer.remove(pointerId)
            } else {
                byPointer[pointerId] = hits
            }
            return hits
        }

        fun moveButtonsOnly(
            pointerId: Int,
            x: Float,
            y: Float,
            width: Float,
            height: Float,
            handedness: Handedness,
            includeAutoShoot: Boolean = true,
        ): List<Control> {
            val hits = activeControls(includeAutoShoot).filter { hitTest(it, x, y, width, height, handedness) }
            if (hits.isEmpty()) {
                byPointer.remove(pointerId)
            } else {
                byPointer[pointerId] = hits
            }
            return hits
        }

        fun suppressSteering() {
            val active = stick ?: return
            suppressedPointerId = active.pointerId
            stickDirections.remove(active.pointerId)
            stick = null
        }

        fun suppressedPointer(): Int? = suppressedPointerId

        fun direction(pointerId: Int, x: Float, y: Float, screenWidth: Float): Direction {
            val s = stick ?: return Direction.NONE
            if (s.pointerId != pointerId) return Direction.NONE
            val d = directionOf(s.originX, s.originY, x, y, screenWidth)
            if (d == Direction.NONE) stickDirections.remove(pointerId) else stickDirections[pointerId] = d
            return d
        }

        fun heldDirection(): Direction = stickDirections.values.firstOrNull() ?: Direction.NONE

        fun steering(): Stick? = stick

        fun count(): Int {
            val fingers = byPointer.keys.toMutableSet()
            stick?.let { fingers.add(it.pointerId) }
            return fingers.size
        }

        fun release(pointerId: Int) {
            byPointer.remove(pointerId)
            stickDirections.remove(pointerId)
            if (stick?.pointerId == pointerId) stick = null
            if (suppressedPointerId == pointerId) suppressedPointerId = null
        }

        fun clear() {
            byPointer.clear()
            stickDirections.clear()
            stick = null
            suppressedPointerId = null
        }

        fun held(): Set<Control> = byPointer.values.flatten().toSet()
    }
}
