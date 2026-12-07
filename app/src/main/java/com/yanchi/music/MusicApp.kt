package com.yanchi.music

import android.app.Application
import com.yanchi.music.core.auth.CookieStore
import com.yanchi.music.core.auth.TokenStore
import com.yanchi.music.core.source.SourceToggle
import com.yanchi.music.data.local.Favorites
import com.yanchi.music.data.local.SearchHistory

class MusicApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CookieStore.init(this)
        SourceToggle.init(this)
        TokenStore.init(this)
        Favorites.init(this)
        SearchHistory.init(this)
    }
}
