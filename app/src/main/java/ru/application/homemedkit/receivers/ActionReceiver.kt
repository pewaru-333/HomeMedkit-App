package ru.application.homemedkit.receivers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationManagerCompat
import ru.application.homemedkit.data.MedicineDatabase
import ru.application.homemedkit.utils.TAKEN_ID
import ru.application.homemedkit.utils.TYPE
import ru.application.homemedkit.utils.extensions.goAsync

class ActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = goAsync {
        val database = MedicineDatabase.getInstance(context)
        val takenId = intent.getLongExtra(TAKEN_ID, 0L)

        if (intent.action == TYPE) database.confirmIntake(takenId)
        else database.takenDAO().setNotified(takenId)

        NotificationManagerCompat.from(context).cancel(takenId.toInt())
    }
}