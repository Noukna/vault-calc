package com.simplecalc.app.store

import android.content.Context
import android.os.SystemClock

/** Etat de session volatil (jamais ecrit sur disque). */
object Session {
    /** true pendant qu'un selecteur de fichiers / une confirmation systeme est ouvert. */
    @Volatile var external = false
    @Volatile var extAt = 0L
    /** true pendant une lecture video/audio ou une operation longue. */
    @Volatile var busy = false
    @Volatile var lastTouch = SystemClock.elapsedRealtime()
    fun touch() { lastTouch = SystemClock.elapsedRealtime() }
}

/** Reglages non sensibles. */
object Prefs {
    private lateinit var sp: android.content.SharedPreferences
    fun init(c: Context) { sp = c.getSharedPreferences("p", Context.MODE_PRIVATE) }
    var autoLockSec: Int
        get() = sp.getInt("a", 60)
        set(v) { sp.edit().putInt("a", v).apply() }
    var deleteOriginals: Boolean
        get() = sp.getBoolean("d", true)
        set(v) { sp.edit().putBoolean("d", v).apply() }
}
