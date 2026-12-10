package com.example.health_app

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate

class HealthApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Aplica o tema escolhido em Ajustes antes de qualquer tela abrir
        AppCompatDelegate.setDefaultNightMode(AppPreferences(this).themeMode.nightMode)
    }
}
