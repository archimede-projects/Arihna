package com.archimedeprojects.arihna.feature.alarms.platform

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import kotlin.math.roundToInt
import com.archimedeprojects.arihna.R
import com.archimedeprojects.arihna.feature.alarms.domain.AdhanVariant
import com.archimedeprojects.arihna.feature.alarms.domain.AlarmDefinition
import com.archimedeprojects.arihna.feature.alarms.domain.AlarmOccurrence
import com.archimedeprojects.arihna.feature.alarms.domain.AlarmPrayer
import com.archimedeprojects.arihna.feature.alarms.domain.AlarmRule
import com.archimedeprojects.arihna.feature.alarms.domain.AlarmSoundProfile

internal data class AlarmRingingPayload(
    val alarmId: String,
    val ruleRevision: Long,
    val title: String,
    val soundProfile: AlarmSoundProfile,
    val isPrayer: Boolean,
    val occurrenceToken: String,
    val ringtoneUri: String? = null,
    val ringtoneTitle: String? = null,
    val playbackVolumePercent: Int = 100,
)

internal fun createAlarmRingingPayload(
    rule: AlarmRule,
    occurrence: AlarmOccurrence,
): AlarmRingingPayload = AlarmRingingPayload(
    alarmId = rule.alarmId,
    ruleRevision = occurrence.ruleRevision,
    title = when (val definition = rule.definition) {
        is AlarmDefinition.PrayerLinked -> definition.prayer.displayName()
        is AlarmDefinition.Custom -> definition.label
    },
    soundProfile = rule.soundProfile,
    isPrayer = rule.definition is AlarmDefinition.PrayerLinked || rule.alarmId == "diagnostic-adhan",
    occurrenceToken = occurrence.occurrenceToken,
    ringtoneUri = rule.ringtoneUri,
    ringtoneTitle = rule.ringtoneTitle,
    playbackVolumePercent = rule.playbackVolumePercent,
)

internal fun shouldDismissRingingActivity(activeAlarmId: String?, endedAlarmId: String?): Boolean =
    !activeAlarmId.isNullOrBlank() && activeAlarmId == endedAlarmId

internal object AlarmRingingIntentContract {
    const val EXTRA_ALARM_ID = "arihna.ringing.alarm_id"
    const val EXTRA_RULE_REVISION = "arihna.ringing.rule_revision"
    const val EXTRA_TITLE = "arihna.ringing.title"
    const val EXTRA_SOUND_PROFILE = "arihna.ringing.sound_profile"
    const val EXTRA_IS_PRAYER = "arihna.ringing.is_prayer"
    const val EXTRA_OCCURRENCE_TOKEN = "arihna.ringing.occurrence_token"
    const val EXTRA_RINGTONE_URI = "arihna.ringing.ringtone_uri"
    const val EXTRA_RINGTONE_TITLE = "arihna.ringing.ringtone_title"
    const val EXTRA_PLAYBACK_VOLUME_PERCENT = "arihna.ringing.playback_volume_percent"

    fun put(intent: Intent, payload: AlarmRingingPayload): Intent = intent.apply {
        putExtra(EXTRA_ALARM_ID, payload.alarmId)
        putExtra(EXTRA_RULE_REVISION, payload.ruleRevision)
        putExtra(EXTRA_TITLE, payload.title)
        putExtra(EXTRA_SOUND_PROFILE, payload.soundProfile.name)
        putExtra(EXTRA_IS_PRAYER, payload.isPrayer)
        putExtra(EXTRA_OCCURRENCE_TOKEN, payload.occurrenceToken)
        putExtra(EXTRA_RINGTONE_URI, payload.ringtoneUri)
        putExtra(EXTRA_RINGTONE_TITLE, payload.ringtoneTitle)
        putExtra(EXTRA_PLAYBACK_VOLUME_PERCENT, payload.playbackVolumePercent.coerceIn(0, 100))
    }

    fun decode(intent: Intent?): AlarmRingingPayload? {
        intent ?: return null
        val alarmId = intent.getStringExtra(EXTRA_ALARM_ID)?.takeIf { it.isNotBlank() } ?: return null
        val ruleRevision = intent.getLongExtra(EXTRA_RULE_REVISION, Long.MIN_VALUE)
        if (ruleRevision <= 0L) return null
        val title = intent.getStringExtra(EXTRA_TITLE)?.takeIf { it.isNotBlank() } ?: return null
        val sound = runCatching {
            AlarmSoundProfile.valueOf(intent.getStringExtra(EXTRA_SOUND_PROFILE).orEmpty())
        }.getOrNull() ?: return null
        val token = intent.getStringExtra(EXTRA_OCCURRENCE_TOKEN)?.takeIf { it.isNotBlank() } ?: return null
        return AlarmRingingPayload(
            alarmId = alarmId,
            ruleRevision = ruleRevision,
            title = title,
            soundProfile = sound,
            isPrayer = intent.getBooleanExtra(EXTRA_IS_PRAYER, false),
            occurrenceToken = token,
            ringtoneUri = intent.getStringExtra(EXTRA_RINGTONE_URI),
            ringtoneTitle = intent.getStringExtra(EXTRA_RINGTONE_TITLE),
            playbackVolumePercent = intent.getIntExtra(EXTRA_PLAYBACK_VOLUME_PERCENT, 100).coerceIn(0, 100),
        )
    }
}

internal object AlarmRingingNotificationFactory {
    const val CHANNEL_PRAYER = "arihna_prayer_alarm_v4"
    const val CHANNEL_PRAYER_HISTORY = "arihna_prayer_history_v1"
    const val CHANNEL_CUSTOM = "arihna_custom_alarm_v4"

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val prayer = NotificationChannel(
            CHANNEL_PRAYER,
            "Adhan e sveglie di preghiera",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "Sveglie collegate agli orari di preghiera"
            setSound(null, null)
            enableVibration(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        val custom = NotificationChannel(
            CHANNEL_CUSTOM,
            "Sveglie personalizzate",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "Sveglie personali create in Arihna"
            setSound(null, null)
            enableVibration(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        manager.createNotificationChannel(prayer)
        manager.createNotificationChannel(custom)
        manager.createNotificationChannel(NotificationChannel(CHANNEL_PRAYER_HISTORY, "Avvisi di preghiera", NotificationManager.IMPORTANCE_LOW).apply {
            setSound(null, null)
            enableVibration(false)
        })
    }

    fun postCompletedPrayer(context: Context, payload: AlarmRingingPayload) {
        if (!AndroidAlarmNotificationPermissionReader(context).isGranted()) return
        ensureChannels(context)
        val notification = NotificationCompat.Builder(context, CHANNEL_PRAYER_HISTORY)
            .setSmallIcon(R.drawable.ic_notification_arihna)
            .setContentTitle(payload.title)
            .setContentText("È il momento della preghiera")
            .setSilent(true)
            .setOngoing(false)
            .setAutoCancel(false)
            .setShowWhen(true)
            .build()
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        runCatching { manager.notify("prayer-history-${payload.occurrenceToken}", notificationId(payload.alarmId), notification) }
    }

    fun build(
        context: Context,
        payload: AlarmRingingPayload,
        fullScreenAccess: AlarmFullScreenAccess = AlarmFullScreenAccess(context),
    ): Notification {
        ensureChannels(context)
        val channel = if (payload.isPrayer) CHANNEL_PRAYER else CHANNEL_CUSTOM
        val activityIntent = AlarmRingingIntentContract.put(
            Intent(context, AlarmRingingActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
                data = Uri.Builder()
                    .scheme("arihna")
                    .authority("ringing")
                    .appendPath(payload.alarmId)
                    .appendPath(payload.occurrenceToken)
                    .build()
            },
            payload,
        )
        val activityPendingIntent = PendingIntent.getActivity(
            context,
            requestCode(payload.alarmId, 1),
            activityIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopPendingIntent = PendingIntent.getService(
            context,
            requestCode(payload.alarmId, 2),
            AlarmRingingService.stopIntent(context, payload.alarmId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val snoozePendingIntent = PendingIntent.getService(
            context,
            requestCode(payload.alarmId, 3),
            AlarmRingingService.snoozeIntent(context, payload),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val subtitle = when (payload.soundProfile) {
            AlarmSoundProfile.ADHAN -> "Adhan in corso"
            AlarmSoundProfile.SYSTEM_DEFAULT -> payload.ringtoneTitle ?: "Sveglia in corso"
            AlarmSoundProfile.SILENT -> "Sveglia in corso"
            AlarmSoundProfile.VIBRATION -> "Solo vibrazione"
        }
        val builder = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_notification_arihna)
            .setContentTitle(payload.title)
            .setContentText(subtitle)
            .setTicker("${payload.title} • Sveglia")
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setAutoCancel(false)
            .setOnlyAlertOnce(false)
            .setShowWhen(true)
            .setWhen(System.currentTimeMillis())
            .setContentIntent(activityPendingIntent)
            .setStyle(NotificationCompat.BigTextStyle().bigText(subtitle))
            .addAction(0, "Interrompi", stopPendingIntent)
            .addAction(0, "Rinvia", snoozePendingIntent)
        if (fullScreenAccess.isGranted()) {
            builder.setFullScreenIntent(activityPendingIntent, true)
        }
        return builder.build()
    }

    fun notificationId(alarmId: String): Int = alarmId.hashCode() and Int.MAX_VALUE

    private fun requestCode(alarmId: String, salt: Int): Int =
        (31 * alarmId.hashCode() + salt) and Int.MAX_VALUE
}

internal interface AlarmStreamVolumeBackend {
    val isVolumeFixed: Boolean
    fun minVolume(): Int
    fun maxVolume(): Int
    fun currentVolume(): Int
    fun setVolume(index: Int)
}

internal class AndroidAlarmStreamVolumeBackend(context: Context) : AlarmStreamVolumeBackend {
    private val audioManager =
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    override val isVolumeFixed: Boolean
        get() = audioManager.isVolumeFixed

    override fun minVolume(): Int = audioManager.getStreamMinVolume(AudioManager.STREAM_ALARM)

    override fun maxVolume(): Int = audioManager.getStreamMaxVolume(AudioManager.STREAM_ALARM)

    override fun currentVolume(): Int = audioManager.getStreamVolume(AudioManager.STREAM_ALARM)

    override fun setVolume(index: Int) {
        audioManager.setStreamVolume(AudioManager.STREAM_ALARM, index, 0)
    }
}

internal data class AlarmStreamVolumeLease(
    val originalIndex: Int,
    val appliedIndex: Int,
)

internal class AlarmStreamVolumeSession(
    private val backend: AlarmStreamVolumeBackend,
) {
    private var lease: AlarmStreamVolumeLease? = null

    fun apply(percent: Int): Boolean {
        restore()
        if (backend.isVolumeFixed) return false
        val min = runCatching { backend.minVolume() }.getOrElse { return false }
        val max = runCatching { backend.maxVolume() }.getOrElse { return false }
        val original = runCatching { backend.currentVolume().coerceIn(min, max) }.getOrElse { return false }
        val target = alarmStreamVolumeIndex(percent, min, max)
        return try {
            backend.setVolume(target)
            val actual = backend.currentVolume().coerceIn(min, max)
            if (actual == target) {
                lease = AlarmStreamVolumeLease(originalIndex = original, appliedIndex = target)
                true
            } else {
                false
            }
        } catch (_: SecurityException) {
            false
        } catch (_: RuntimeException) {
            false
        }
    }

    fun restore() {
        val active = lease ?: return
        lease = null
        runCatching {
            if (!backend.isVolumeFixed && backend.currentVolume() == active.appliedIndex) {
                backend.setVolume(active.originalIndex)
            }
        }
    }
}

internal fun alarmStreamVolumeIndex(percent: Int, min: Int, max: Int): Int {
    val low = min.coerceAtMost(max)
    val high = max.coerceAtLeast(min)
    if (high <= low) return low
    val normalized = percent.coerceIn(0, 100)
    if (normalized == 0) return low
    return (low + ((high - low) * (normalized / 100f))).roundToInt().coerceIn(low, high)
}

internal fun effectivePlaybackGain(percent: Int, streamVolumeApplied: Boolean): Float =
    if (streamVolumeApplied && percent.coerceIn(0, 100) > 0) 1f else playbackGain(percent)

class AlarmRingingService : Service() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var mediaPlayer: MediaPlayer? = null
    private var vibrating = false
    private val vibrator: Vibrator by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }
    }
    private fun startVibration() {
        runCatching {
            if (vibrator.hasVibrator()) {
                vibrator.vibrate(
                    VibrationEffect.createWaveform(longArrayOf(0, 650, 400, 650, 500), 0),
                )
                vibrating = true
            }
        }
    }
    private fun stopVibration() {
        if (vibrating) runCatching { vibrator.cancel() }
        vibrating = false
    }
    private var activeNotificationId: Int? = null
    private var activeAlarmId: String? = null
    private val alarmStreamVolumeSession by lazy {
        AlarmStreamVolumeSession(AndroidAlarmStreamVolumeBackend(this))
    }
    private val ringingOverlay by lazy { AlarmRingingOverlay(this) }
    private var activePayload: AlarmRingingPayload? = null
    private val safetyStop = Runnable { stopRinging() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            val requestedAlarmId = intent.getStringExtra(AlarmRingingIntentContract.EXTRA_ALARM_ID)
            if (requestedAlarmId == null || requestedAlarmId == activeAlarmId) {
                stopRinging()
            }
            return START_NOT_STICKY
        }

        if (intent?.action == ACTION_SNOOZE) {
            val payload = AlarmRingingIntentContract.decode(intent)
            if (payload != null && payload == activePayload && !payload.isPrayer && AlarmSnoozeScheduler(this).schedule(payload)) {
                stopRinging()
            }
            return START_NOT_STICKY
        }

        val payload = AlarmRingingIntentContract.decode(intent) ?: run {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        mainHandler.removeCallbacks(safetyStop)
        val previous = activePayload
        if (previous != null) {
            ringingOverlay.hide()
            activeNotificationId?.let { (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(it) }
            if (previous.alarmId != payload.alarmId) AlarmRingingActivity.finishIfRinging(previous.alarmId)
            if (previous.isPrayer) AlarmRingingNotificationFactory.postCompletedPrayer(this, previous)
        }
        stopAudioOnly()
        activePayload = payload
        activeAlarmId = payload.alarmId
        activeNotificationId = AlarmRingingNotificationFactory.notificationId(payload.alarmId)
        val notification = AlarmRingingNotificationFactory.build(this, payload)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                activeNotificationId ?: 1,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
            )
        } else {
            startForeground(activeNotificationId ?: 1, notification)
        }
        val streamVolumeApplied = if (payload.soundProfile == AlarmSoundProfile.SILENT ||
            payload.soundProfile == AlarmSoundProfile.VIBRATION) {
            false
        } else {
            alarmStreamVolumeSession.apply(payload.playbackVolumePercent)
        }
        if (payload.soundProfile == AlarmSoundProfile.VIBRATION) startVibration()
        startAudio(
            payload.soundProfile,
            payload.ringtoneUri,
            payload.playbackVolumePercent,
            streamVolumeApplied,
            payload,
        )
        if (payload.soundProfile != AlarmSoundProfile.SILENT &&
            payload.soundProfile != AlarmSoundProfile.VIBRATION && mediaPlayer == null) {
            alarmStreamVolumeSession.restore()
        }
        ringingOverlay.show(
            payload = payload,
            onStop = { stopRinging() },
            onSnooze = {
                if (!payload.isPrayer && activePayload == payload && AlarmSnoozeScheduler(this).schedule(payload)) {
                    stopRinging()
                }
            },
        )
        mainHandler.removeCallbacks(safetyStop)
        alertTimeoutMillis(payload.isPrayer, payload.soundProfile, mediaPlayer != null)?.let { timeout ->
            mainHandler.postDelayed(safetyStop, timeout)
        }
        return START_NOT_STICKY
    }

    private fun startAudio(
        profile: AlarmSoundProfile,
        selectedRingtoneUri: String?,
        playbackVolumePercent: Int,
        streamVolumeApplied: Boolean,
        payload: AlarmRingingPayload,
    ) {
        if (profile == AlarmSoundProfile.SILENT || profile == AlarmSoundProfile.VIBRATION) return
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val gain = effectivePlaybackGain(playbackVolumePercent, streamVolumeApplied)

        if (profile == AlarmSoundProfile.ADHAN) {
            val variant = AdhanVariant.fromStorage(selectedRingtoneUri)
            val player = MediaPlayer()
            try {
                player.setAudioAttributes(attributes)
                resources.openRawResourceFd(adhanRawResource(variant)).use { descriptor ->
                    player.setDataSource(
                        descriptor.fileDescriptor,
                        descriptor.startOffset,
                        descriptor.length,
                    )
                }
                player.isLooping = !payload.isPrayer
                player.setVolume(gain, gain)
                player.prepare()
                var remainingPlays = adhanRepeatCount(variant)
                player.setOnCompletionListener { completed ->
                    remainingPlays -= 1
                    if (remainingPlays > 0 && mediaPlayer === completed) {
                        runCatching {
                            completed.seekTo(0)
                            completed.start()
                        }.onFailure {
                            val wasActive = mediaPlayer === completed
                            if (wasActive) mediaPlayer = null
                            completed.release()
                            alarmStreamVolumeSession.restore()
                            if (wasActive && shouldAutoEndRingingOnNaturalCompletion(profile) && payload.isPrayer) {
                                mainHandler.post {
                                    if (activePayload == payload && mediaPlayer == null) {
                                        stopRinging()
                                    }
                                }
                            }
                        }
                    } else {
                        val wasActive = mediaPlayer === completed
                        if (wasActive) mediaPlayer = null
                        completed.release()
                        alarmStreamVolumeSession.restore()
                        if (wasActive && shouldAutoEndRingingOnNaturalCompletion(profile) && payload.isPrayer) {
                            mainHandler.post {
                                if (activePayload == payload && mediaPlayer == null) {
                                    stopRinging()
                                }
                            }
                        }
                    }
                }
                mediaPlayer = player
                player.start()
            } catch (_: Throwable) {
                player.release()
                mediaPlayer = null
            }
            return
        }

        if (profile == AlarmSoundProfile.SYSTEM_DEFAULT && isArihnaClassicAlarm(selectedRingtoneUri)) {
            val player = MediaPlayer()
            try {
                player.setAudioAttributes(attributes)
                resources.openRawResourceFd(arihnaClassicAlarmRawResource()).use { descriptor ->
                    player.setDataSource(
                        descriptor.fileDescriptor,
                        descriptor.startOffset,
                        descriptor.length,
                    )
                }
                player.isLooping = true
                player.setVolume(gain, gain)
                player.prepare()
                mediaPlayer = player
                player.start()
            } catch (_: Throwable) {
                player.release()
                mediaPlayer = null
            }
            return
        }

        val candidates = buildList<Uri> {
            selectedRingtoneUri?.let { raw ->
                runCatching { Uri.parse(raw) }.getOrNull()?.let(::add)
            }
            RingtoneManager.getActualDefaultRingtoneUri(
                this@AlarmRingingService,
                RingtoneManager.TYPE_ALARM,
            )?.let(::add)
            add(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM))
        }.distinct()
        for (uri in candidates) {
            val player = MediaPlayer()
            val started = runCatching {
                player.setAudioAttributes(attributes)
                player.setDataSource(this, uri)
                player.isLooping = true
                player.setVolume(gain, gain)
                player.prepare()
                player.start()
            }.isSuccess
            if (started) {
                mediaPlayer = player
                return
            }
            player.release()
        }
        mediaPlayer = null
    }

    private fun stopAudioOnly() {
        stopVibration()
        mediaPlayer?.let { player ->
            runCatching { if (player.isPlaying) player.stop() }
            player.release()
        }
        mediaPlayer = null
        alarmStreamVolumeSession.restore()
    }

    private fun stopRinging() {
        val finishedAlarmId = activeAlarmId
        val finishedPayload = activePayload
        activePayload = null
        mainHandler.removeCallbacks(safetyStop)
        ringingOverlay.hide()
        stopAudioOnly()
        activeNotificationId?.let { id ->
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(id)
        }
        activeNotificationId = null
        activeAlarmId = null
        finishedAlarmId?.let(AlarmRingingActivity::finishIfRinging)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        if (finishedPayload?.isPrayer == true) AlarmRingingNotificationFactory.postCompletedPrayer(this, finishedPayload)
        stopSelf()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(safetyStop)
        ringingOverlay.hide()
        stopAudioOnly()
        activeNotificationId?.let { id ->
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(id)
        }
        activeNotificationId = null
        activeAlarmId = null
        super.onDestroy()
    }

    companion object {
        private const val ACTION_RING = "com.archimedeprojects.arihna.action.RING_ALARM"
        private const val ACTION_STOP = "com.archimedeprojects.arihna.action.STOP_ALARM"
        private const val ACTION_SNOOZE = "com.archimedeprojects.arihna.action.SNOOZE_ALARM"

        fun ringIntent(context: Context, rule: AlarmRule, occurrence: AlarmOccurrence): Intent =
            ringPayloadIntent(context, createAlarmRingingPayload(rule, occurrence))

        internal fun ringPayloadIntent(context: Context, payload: AlarmRingingPayload): Intent =
            AlarmRingingIntentContract.put(
                Intent(context, AlarmRingingService::class.java).setAction(ACTION_RING),
                payload,
            )

        fun stopIntent(context: Context, alarmId: String): Intent =
            Intent(context, AlarmRingingService::class.java).apply {
                action = ACTION_STOP
                putExtra(AlarmRingingIntentContract.EXTRA_ALARM_ID, alarmId)
                data = Uri.Builder()
                    .scheme("arihna")
                    .authority("ringing-stop")
                    .appendPath(alarmId)
                    .build()
            }

        internal fun snoozeIntent(context: Context, payload: AlarmRingingPayload): Intent =
            AlarmRingingIntentContract.put(
                Intent(context, AlarmRingingService::class.java).apply {
                    action = ACTION_SNOOZE
                    data = Uri.Builder()
                        .scheme("arihna")
                        .authority("ringing-snooze-action")
                        .appendPath(payload.alarmId)
                        .appendPath(payload.occurrenceToken)
                        .build()
                },
                payload,
            )
    }
}

internal fun alertTimeoutMillis(isPrayer: Boolean, profile: AlarmSoundProfile, audioStarted: Boolean): Long? =
    if (!isPrayer || (profile == AlarmSoundProfile.ADHAN && audioStarted)) null else 10_000L

internal fun shouldAutoEndRingingOnNaturalCompletion(profile: AlarmSoundProfile): Boolean =
    profile == AlarmSoundProfile.ADHAN

internal fun playbackGain(percent: Int): Float = percent.coerceIn(0, 100) / 100f

internal fun adhanRepeatCount(variant: AdhanVariant): Int = 1

internal fun adhanRawResource(variant: AdhanVariant): Int = when (variant) {
    AdhanVariant.CLASSIC -> R.raw.adhan_cc0
    AdhanVariant.BEAUTIFUL -> R.raw.adhan_beautiful_cc0
    AdhanVariant.SHORT -> R.raw.adhan_short_cc0
    AdhanVariant.TAKBIR_X2 -> R.raw.takbir_makkah_x2_cc_by
    AdhanVariant.EXTENDED -> R.raw.adhan_extended_cc_by_sa
    AdhanVariant.COMPACT -> R.raw.adhan_compact_pd
    AdhanVariant.ALTERNATIVE -> R.raw.adhan_alternative_cc_by_sa
}

private fun AlarmPrayer.displayName(): String = when (this) {
    AlarmPrayer.FAJR -> "Fajr"
    AlarmPrayer.DHUHR -> "Dhuhr"
    AlarmPrayer.ASR -> "Asr"
    AlarmPrayer.MAGHRIB -> "Maghrib"
    AlarmPrayer.ISHA -> "Isha"
}
