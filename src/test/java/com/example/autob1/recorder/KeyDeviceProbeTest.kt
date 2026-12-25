package com.example.autob1.recorder

import org.junit.Assert.assertEquals
import org.junit.Test

class KeyDeviceProbeTest {

    // Trimmed `getevent -pl` from a Xiaomi phone: volume up and down are on different devices.
    private val dump = """
        add device 3: /dev/input/event6
          name:     "fts_ts"
          events:
            ABS (0003): ABS_MT_POSITION_X     : value 0, min 0, max 17279
        add device 6: /dev/input/event3
          name:     "pmic_resin"
          events:
            KEY (0001): KEY_VOLUMEDOWN       
        add device 8: /dev/input/event1
          name:     "gpio-keys"
          events:
            KEY (0001): KEY_VOLUMEUP          KEY_VOLUMEUPX
    """.trimIndent()

    @Test
    fun findsTheDeviceOfEachKey() {
        assertEquals(listOf("/dev/input/event1"), KeyDeviceProbe.devicesWithKey(dump, "KEY_VOLUMEUP"))
        assertEquals(listOf("/dev/input/event3"), KeyDeviceProbe.devicesWithKey(dump, "KEY_VOLUMEDOWN"))
        assertEquals(emptyList<String>(), KeyDeviceProbe.devicesWithKey(dump, "KEY_CAMERA"))
    }
}
