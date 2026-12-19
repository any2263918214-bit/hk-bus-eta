package com.hkbuseta.widget

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** v2.12.19：小工具「是／不是／追蹤／知道了」同 60 秒到期 alarm 嘅入口（非導出，只收显式 PendingIntent）。 */
class BoardingActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val id = intent.getLongExtra(BoardingManager.EXTRA_EVENT_ID, 0L)
        val app = context.applicationContext
        when (action) {
            BoardingManager.ACTION_YES -> BoardingManager.onYes(app, id)
            BoardingManager.ACTION_NO -> BoardingManager.onNo(app, id)
            BoardingManager.ACTION_TIMEOUT -> BoardingManager.onTimeout(app, id)
            BoardingManager.ACTION_DISMISS -> BoardingManager.onDismiss(app, id)
            BoardingManager.ACTION_TRACK -> BoardingManager.onTrack(app, id)
        }
    }
}
