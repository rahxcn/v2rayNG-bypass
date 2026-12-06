package com.v2ray.ang.bypass

import com.v2ray.ang.ui.shortcut.TaskerActivity

/**
 * Flavor-distinct Tasker plugin configuration activity so Tasker's class-name-based
 * plugin ID does not collide with upstream com.v2ray.ang when installed side-by-side.
 */
class BypassTaskerActivity : TaskerActivity()
