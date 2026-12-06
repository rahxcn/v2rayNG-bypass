package com.v2ray.ang.bypass

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.v2ray.ang.receiver.TaskerReceiver

/**
 * Flavor-distinct Tasker FIRE_SETTING receiver delegating to upstream TaskerReceiver.
 */
class BypassTaskerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        TaskerReceiver().onReceive(context, intent)
    }
}
