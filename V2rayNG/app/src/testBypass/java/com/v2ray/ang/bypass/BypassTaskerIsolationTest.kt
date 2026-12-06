package com.v2ray.ang.bypass

import com.v2ray.ang.receiver.TaskerReceiver
import com.v2ray.ang.ui.shortcut.TaskerActivity
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BypassTaskerIsolationTest {

    @Test
    fun bypassTaskerComponents_haveDistinctClassNamesFromUpstream() {
        assertNotEquals(
            TaskerActivity::class.java.name,
            BypassTaskerActivity::class.java.name
        )
        assertNotEquals(
            TaskerReceiver::class.java.name,
            BypassTaskerReceiver::class.java.name
        )
        assertTrue(TaskerActivity::class.java.isAssignableFrom(BypassTaskerActivity::class.java))
    }
}
