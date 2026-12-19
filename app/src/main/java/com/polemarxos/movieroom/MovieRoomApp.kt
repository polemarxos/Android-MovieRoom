package com.polemarxos.movieroom

import android.app.Application
import com.polemarxos.movieroom.core.GuestRoom

class MovieRoomApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        Session.init(this)
        GuestRoom.clientVersion = BuildConfig.VERSION_NAME
    }
}
