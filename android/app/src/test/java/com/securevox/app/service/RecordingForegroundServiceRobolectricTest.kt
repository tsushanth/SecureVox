package com.securevox.app.service

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Looper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The service against Robolectric's Android: foreground with a Stop action, and gone when the recording ends. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RecordingForegroundServiceRobolectricTest {
    @Before @After fun reset() = RecordingSession.end()

    @Test
    fun manifestDeclaresTheMicrophoneType() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val info = app.packageManager.getServiceInfo(
            android.content.ComponentName(app, RecordingForegroundService::class.java), 0
        )
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE, info.foregroundServiceType)
        assertFalse(info.exported)
    }

    @Test
    fun goesForegroundWithAStopActionWhileARecordingIsOn() {
        RecordingSession.begin()
        val controller = Robolectric.buildService(RecordingForegroundService::class.java, Intent()).create()
        val service = controller.get()
        service.onStartCommand(Intent(), 0, 1)

        val shadow = shadowOf(service as Service)
        val notification = shadow.lastForegroundNotification
        assertNotNull("no foreground notification", notification)
        assertEquals(1, notification!!.actions.size)
        assertTrue(shadow.isLastForegroundNotificationAttached)
    }

    @Test
    fun leavesTheForegroundWhenTheRecordingEnds() {
        RecordingSession.begin()
        val service = Robolectric.buildService(RecordingForegroundService::class.java, Intent()).create().get()
        service.onStartCommand(Intent(), 0, 1)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(shadowOf(service as Service).isForegroundStopped)

        RecordingSession.end()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(shadowOf(service).isForegroundStopped)
        assertTrue(shadowOf(service).isStoppedBySelf)
    }

    @Test
    fun startedWithNoRecordingItStopsAtOnce() {
        val service = Robolectric.buildService(RecordingForegroundService::class.java, Intent()).create().get()
        service.onStartCommand(Intent(), 0, 1)
        assertTrue(shadowOf(service as Service).isStoppedBySelf)
    }

    @Test
    fun stopButtonWithNobodyListeningEndsTheService() {
        RecordingSession.begin()
        val service = Robolectric.buildService(RecordingForegroundService::class.java, Intent()).create().get()
        service.onStartCommand(Intent().setAction(RecordingForegroundService.ACTION_STOP), 0, 1)
        assertTrue(shadowOf(service as Service).isStoppedBySelf)
    }
}
