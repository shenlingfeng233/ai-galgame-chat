package com.ai.galgame.chat

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.time.Duration
import java.time.LocalTime
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

private const val WORK_NAME = "proactive-messages"
private const val CHANNEL_ID = "proactive-messages"
private val timePattern = Regex("(?:[01][0-9]|2[0-3]):[0-5][0-9]")
private val dailyGrace = Duration.ofHours(3)
private val idleThreshold = TimeUnit.HOURS.toMillis(24)

object Proactive {
    private var scheduled: Boolean? = null

    @Synchronized
    fun sync(context: Context, library: Library) {
        val enabled = library.settings.proactive && library.characters.any(Character::proactive)
        if (scheduled == enabled) return

        val workManager = WorkManager.getInstance(context.applicationContext)
        if (enabled) {
            val work = PeriodicWorkRequestBuilder<ProactiveWorker>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            workManager.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, work)
        } else {
            workManager.cancelUniqueWork(WORK_NAME)
        }
        scheduled = enabled
    }
}

class ProactiveWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? ChatApp ?: return Result.failure()
        val store = app.store
        val initial = store.state.value
        if (!initial.settings.proactive) return Result.success()

        val history = app.getSharedPreferences(WORK_NAME, Context.MODE_PRIVATE)
        for (characterId in initial.characters.filter { it.proactive }.map { it.id }) {
            currentCoroutineContext().ensureActive()
            val library = store.state.value
            if (!library.settings.proactive) break
            val character = library.characters.firstOrNull { it.id == characterId && it.proactive } ?: continue
            val now = ZonedDateTime.now()
            val conversations = library.conversations.filter { it.characterId == characterId }
            val messages = conversations.asSequence().flatMap { it.messages.asSequence() }
            val lastProactive = messages.filter {
                it.role == Role.ASSISTANT && it.proactive && it.state == MessageState.COMPLETE && it.text.isNotBlank()
            }.maxOfOrNull { it.time } ?: Long.MIN_VALUE
            // Conversation history covers a process stop before the dedupe markers were saved.
            val dailyKey = "day:$characterId"
            val userKey = "user:$characterId"
            val daily = dailySlot(now, character.time)?.takeIf { slot ->
                history.getLong(dailyKey, Long.MIN_VALUE) < slot.toLocalDate().toEpochDay() &&
                    lastProactive < slot.toInstant().toEpochMilli()
            }
            val latestUser = conversations.asSequence().flatMap { conversation ->
                conversation.messages.asSequence()
                    .filter { it.role == Role.USER && (it.text.isNotBlank() || it.attachments.isNotEmpty()) }
                    .map { conversation to it }
            }.maxWithOrNull(compareBy({ it.second.time }, { it.first.updated }))
            val userTime = latestUser?.second?.time
            val contextual = character.contextual && now.hour in 8 until 22 && userTime != null &&
                userTime <= now.toInstant().toEpochMilli() - idleThreshold &&
                userTime > maxOf(lastProactive, history.getLong(userKey, Long.MIN_VALUE))
            if (daily == null && !contextual) continue

            val existing = if (daily != null) conversations.maxByOrNull { it.updated } else latestUser?.first
            val reason = if (daily != null) "到了角色设定的每日主动消息时间" else "距离用户上次发消息已超过一天"
            val conversationId = try {
                val id = existing?.id ?: store.createConversation(characterId)
                if (app.engine.proactive(id, reason).isNullOrBlank()) continue
                id
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A failed attempt can be picked up on the next periodic run.
                continue
            }

            history.edit().apply {
                if (daily != null) putLong(dailyKey, daily.toLocalDate().toEpochDay())
                if (userTime != null) putLong(userKey, userTime)
            }.apply()
            currentCoroutineContext().ensureActive()
            val current = store.state.value
            if (current.settings.proactive && current.characters.any { it.id == characterId && it.proactive } &&
                current.conversations.any { it.id == conversationId }
            ) {
                notifyConversation(conversationId)
            }
        }
        return Result.success()
    }

    private fun notifyConversation(conversationId: String) {
        val context = applicationContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (!manager.areNotificationsEnabled()) return

        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "主动消息", NotificationManager.IMPORTANCE_DEFAULT),
        )
        val notification = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("新的主动消息")
            .setContentText("打开应用查看")
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
        context.packageManager.getLaunchIntentForPackage(context.packageName)?.let { intent ->
            intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            intent.data = Uri.Builder().scheme("aichat").authority("conversation").appendPath(conversationId).build()
            intent.putExtra("conversationId", conversationId)
            notification.setContentIntent(
                PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
            )
        }
        try {
            manager.notify(conversationId, 1, notification.build())
        } catch (_: SecurityException) {
            // Permission may have been revoked since the initial check.
        }
    }
}

private fun dailySlot(now: ZonedDateTime, value: String): ZonedDateTime? {
    if (!timePattern.matches(value)) return null
    val time = LocalTime.parse(value)
    val today = now.toLocalDate().atTime(time).atZone(now.zone)
    // Keep late-night slots eligible when the grace window crosses midnight.
    val slot = if (today.isAfter(now)) now.toLocalDate().minusDays(1).atTime(time).atZone(now.zone) else today
    return slot.takeIf { Duration.between(it, now) < dailyGrace }
}
