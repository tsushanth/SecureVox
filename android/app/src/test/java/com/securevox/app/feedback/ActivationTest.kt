package com.securevox.app.feedback

import org.junit.Assert.assertEquals
import org.junit.Test

class ActivationTest {
    private class MapStore : Activation.Store {
        val m = mutableMapOf<String, String>()
        override fun get(key: String) = m[key]
        override fun put(key: String, value: String) { m[key] = value }
    }

    @Test fun freshInstallSendsFirstOpenOnceAndCoreOnce() {
        val store = MapStore(); val sent = mutableListOf<String>()
        val t = Activation.Tracker(store) { sent += it; true }
        t.start(freshInstall = true); t.start(freshInstall = true)
        t.coreDone(); t.coreDone()
        Activation.Tracker(store) { sent += it; true }.start(freshInstall = false) // next process: still fresh, nothing new
        assertEquals(listOf("act_first_open", "act_core_done"), sent)
    }

    @Test fun olderInstallUsesUpdNames() {
        val sent = mutableListOf<String>()
        val t = Activation.Tracker(MapStore()) { sent += it; true }
        t.start(freshInstall = false); t.coreDone()
        assertEquals(listOf("act_first_open_upd", "act_core_done_upd"), sent)
    }

    @Test fun failedSendStaysPendingAndRetriesNextStart() {
        val store = MapStore(); val sent = mutableListOf<String>(); var online = false
        val t = Activation.Tracker(store) { if (online) { sent += it; true } else false }
        t.start(freshInstall = true); t.coreDone()
        assertEquals(emptyList<String>(), sent)
        online = true
        Activation.Tracker(store) { sent += it; true }.start(freshInstall = false)
        assertEquals(listOf("act_first_open", "act_core_done"), sent)
    }
}
