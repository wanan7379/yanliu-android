package com.yanchi.music

import android.app.Application
import com.yanchi.music.core.auth.CookieStore
import com.yanchi.music.core.auth.TokenStore
import com.yanchi.music.core.source.SourceToggle

class MusicApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CookieStore.init(this)
        SourceToggle.init(this)
        TokenStore.init(this)
    }
}
