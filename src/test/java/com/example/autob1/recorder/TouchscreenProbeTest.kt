package com.example.autob1.recorder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TouchscreenProbeTest {

    private val sample = """
        add device 1: /dev/input/event4
          bus:      0000
          vendor    0000
          product   0000
          version   0000
          name:     "gpio-keys"
          location: "gpio-keys/input0"
          id:       ""
          version:  1.0.1
          events:
            KEY (0001): KEY_VOLUMEDOWN        KEY_VOLUMEUP          KEY_POWER
          input props:
            <none>
        add device 2: /dev/input/event5
          name:     "stylus_digitizer"
          events:
            ABS (0003): ABS_MT_POSITION_X     : value 0, min 0, max 20000, fuzz 0, flat 0, resolution 0
                        ABS_MT_POSITION_Y     : value 0, min 0, max 30000, fuzz 0, flat 0, resolution 0
        add device 3: /dev/input/event2
          bus:      0000
          name:     "sec_touchscreen"
          events:
            KEY (0001): BTN_TOOL_FINGER       BTN_TOUCH
            ABS (0003): ABS_MT_SLOT           : value 0, min 0, max 9, fuzz 0, flat 0, resolution 0
                        ABS_MT_TOUCH_MAJOR    : value 0, min 0, max 255, fuzz 0, flat 0, resolution 0
                        ABS_MT_POSITION_X     : value 0, min 0, max 4095, fuzz 0, flat 0, resolution 0
                        ABS_MT_POSITION_Y     : value 0, min 0, max 8191, fuzz 0, flat 0, resolution 0
                        ABS_MT_TRACKING_ID    : value 0, min 0, max 65535, fuzz 0, flat 0, resolution 0
          input props:
            INPUT_PROP_DIRECT
    """.trimIndent()

    @Test
    fun prefersDeviceNamedTouch() {
        val info = TouchscreenProbe.parse(sample)!!
        assertEquals("/dev/input/event2", info.devicePath)
        assertEquals("sec_touchscreen", info.name)
        assertEquals(0, info.minX); assertEquals(4095, info.maxX)
        assertEquals(0, info.minY); assertEquals(8191, info.maxY)
    }

    @Test
    fun fallsBackToFirstMultiTouchDevice() {
        val text = sample.replace("sec_touchscreen", "fts_ts")
        assertEquals("/dev/input/event5", TouchscreenProbe.parse(text)!!.devicePath)
    }

    @Test
    fun returnsNullWithoutTouchDevice() {
        assertNull(TouchscreenProbe.parse("add device 1: /dev/input/event0\n  name: \"gpio-keys\"\n"))
    }
}
