package com.mseshank.sem

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.ViewModelProvider
import com.mseshank.sem.ui.SemScreen
import com.mseshank.sem.ui.SemViewModel

class MainActivity : ComponentActivity() {
    private lateinit var model: SemViewModel
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        model = ViewModelProvider(this)[SemViewModel::class.java]
        setContent { SemScreen(model) }
    }
    override fun onStart() { super.onStart(); if (::model.isInitialized) model.foreground(true) }
    override fun onStop() {
        // A rotation retains this ViewModel and connection; leaving the app releases the radio.
        if (!isChangingConfigurations && ::model.isInitialized) model.foreground(false)
        super.onStop()
    }
}
