package ru.application.homemedkit.ui.screens

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.view.WindowManager.LayoutParams.FLAG_ALLOW_LOCK_WHILE_SCREEN_ON
import android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.launch
import ru.application.homemedkit.R
import ru.application.homemedkit.data.MedicineDatabase
import ru.application.homemedkit.models.states.IntakeFullScreenState
import ru.application.homemedkit.ui.elements.MedicineImage
import ru.application.homemedkit.ui.elements.VectorIcon
import ru.application.homemedkit.utils.ACTION_CLOSE_ALL_FULL_SCREEN_INTENTS
import ru.application.homemedkit.utils.Formatter
import ru.application.homemedkit.utils.IS_ENOUGH_IN_STOCK
import ru.application.homemedkit.utils.TAKEN_ID

@Composable
fun IntakeFullScreen(medicineId: Long, takenId: Long, amount: Double, onBack: (() -> Unit)? = null) {
    val context = LocalContext.current
    val activity = LocalActivity.current as? ComponentActivity
    val scope = rememberCoroutineScope()

    val database = remember(context) { MedicineDatabase.getInstance(context.applicationContext) }
    val manager = NotificationManagerCompat.from(context)

    var isProcessing by remember(takenId) { mutableStateOf(false) }
    var screenState by remember(database, takenId, medicineId) {
        mutableStateOf<IntakeFullScreenState>(IntakeFullScreenState.Loading)
    }

    LaunchedEffect(database, takenId, medicineId) {
        val intake = database.takenDAO().getById(takenId)
        val medicine = intake?.medicine

        screenState = if (intake == null || medicine == null || medicine.id != medicineId) {
            IntakeFullScreenState.Missing
        } else {
            IntakeFullScreenState.Ready(
                intake = intake,
                medicine = medicine,
                image = database.medicineDAO().getMedicineImage(medicine.id)
            )
        }
    }

    fun runAction(action: suspend () -> Unit) {
        if (isProcessing) return
        isProcessing = true

        scope.launch {
            try {
                action()
            } finally {
                isProcessing = false
            }
        }
    }

    fun closeNotification() {
        manager.cancel(takenId.toInt())
        manager.cancel(Int.MAX_VALUE)

        if (onBack != null) {
            onBack()
        } else {
            activity?.finishAndRemoveTask()
        }
    }

    fun onDismiss() = runAction {
        database.takenDAO().setNotified(takenId)
        closeNotification()
    }

    fun onConfirm() = runAction {
        database.confirmIntake(takenId)
        closeNotification()
    }

    fun onConfirmAll() = runAction {
        for (item in manager.activeNotifications) {
            if (item.packageName == context.packageName && item.notification.extras.containsKey(IS_ENOUGH_IN_STOCK)) {
                val takenId = item.notification.extras.getLong(TAKEN_ID)

                database.confirmIntake(takenId)
                manager.cancel(takenId.toInt())
            }
        }

        manager.cancel(Int.MAX_VALUE)

        if (onBack != null) {
            onBack()
        } else {
            context.sendBroadcast(Intent(ACTION_CLOSE_ALL_FULL_SCREEN_INTENTS).setPackage(context.packageName))
        }
    }

    DisposableEffect(Unit) {
        activity?.window?.addFlags(FLAG_KEEP_SCREEN_ON or FLAG_ALLOW_LOCK_WHILE_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            activity?.setTurnScreenOn(true)
            activity?.setShowWhenLocked(true)
        }

        onDispose {
            activity?.window?.clearFlags(FLAG_KEEP_SCREEN_ON or FLAG_ALLOW_LOCK_WHILE_SCREEN_ON)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                activity?.setTurnScreenOn(false)
                activity?.setShowWhenLocked(false)
            }
        }
    }

    DisposableEffect(Unit) {
        val closeReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (onBack != null) onBack()
                else activity?.finishAndRemoveTask()
            }
        }

        ContextCompat.registerReceiver(
            /* context = */ context,
            /* receiver = */ closeReceiver,
            /* filter = */ IntentFilter(ACTION_CLOSE_ALL_FULL_SCREEN_INTENTS),
            /* flags = */ ContextCompat.RECEIVER_NOT_EXPORTED
        )

        onDispose {
            context.unregisterReceiver(closeReceiver)
        }
    }

    when (val result = screenState) {
        IntakeFullScreenState.Loading -> {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        }

        IntakeFullScreenState.Missing -> {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.text_no_data_found))
            }
        }

        is IntakeFullScreenState.Ready -> {
            val (intake, medicine, image) = result
            val activeNotifications = manager.activeNotifications
            val showConfirmAll = activeNotifications.size > 1 && activeNotifications.none { item ->
                item.packageName == context.packageName &&
                    !item.notification.extras.getBoolean(IS_ENOUGH_IN_STOCK, true)
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background)
                    .padding(16.dp)
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .padding(top = 32.dp)
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                ) {
                    Text(
                        text = stringResource(R.string.text_taking_medicine),
                        style = MaterialTheme.typography.headlineLargeEmphasized.copy(
                            fontWeight = FontWeight.W500
                        )
                    )

                    AssistChip(
                        onClick = {},
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.3f)),
                        label = {
                            Text(
                                text = Formatter.timeFormat(intake.trigger),
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        },
                        leadingIcon = {
                            VectorIcon(
                                icon = R.drawable.vector_time,
                                tint = MaterialTheme.colorScheme.onErrorContainer
                            )
                        },
                        colors = AssistChipDefaults.assistChipColors().copy(
                            containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.8f)
                        )
                    )
                }

                Card(
                    shape = RoundedCornerShape(32.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 32.dp)
                        .align(Alignment.Center)
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp)
                    ) {
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier.size(140.dp),
                            shape = CircleShape
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                MedicineImage(image, Modifier.size(96.dp))
                            }
                        }

                        Spacer(Modifier.height(32.dp))

                        InfoRow(R.string.text_title, medicine.nameAlias.ifEmpty(medicine::productName))
                        HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp), thickness = 0.5.dp)

                        InfoRow(R.string.text_intake_amount, "${Formatter.decimalFormat(amount)} ${stringResource(medicine.doseType.title)}")
                        HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp), thickness = 0.5.dp)

                        InfoRow(R.string.text_remainder_after, "${Formatter.decimalFormat(medicine.prodAmount.minus(amount))} ${stringResource(medicine.doseType.title)}")
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Bottom,
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.BottomCenter)
                ) {
                    TextButton(
                        onClick = ::onDismiss,
                        enabled = !isProcessing,
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        content = { Text(stringResource(R.string.intake_text_not_taken)) }
                    )

                    Column(Modifier.animateContentSize(), Arrangement.spacedBy(8.dp), Alignment.End) {
                        FilledTonalButton(
                            onClick = ::onConfirm,
                            enabled = !isProcessing,
                            content = { Text(stringResource(R.string.intake_text_taken)) }
                        )

                        AnimatedVisibility(showConfirmAll) {
                            Button(
                                onClick = ::onConfirmAll,
                                enabled = !isProcessing,
                                content = { Text(stringResource(R.string.text_action_intake_all_accept)) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InfoRow(@StringRes label: Int, value: String) =
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Text(
            text = stringResource(label),
            style = MaterialTheme.typography.bodyMedium.copy(
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        )
        Text(
            text = value,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 8.dp),
            style = MaterialTheme.typography.bodyLarge.copy(
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.SemiBold
            )
        )
    }