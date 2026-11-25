package com.mseshank.sem

import android.app.Application
import com.mseshank.sem.ui.SemSession

class SemApplication : Application() {
    val session by lazy { SemSession(this) }
}
