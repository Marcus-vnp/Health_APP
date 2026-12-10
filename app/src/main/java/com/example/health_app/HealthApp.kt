package com.example.health_app

import android.app.Application
import android.content.ComponentCallbacks2
import androidx.appcompat.app.AppCompatDelegate
import com.example.health_app.models.LlmHolder

class HealthApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Aplica o tema escolhido em Ajustes antes de qualquer tela abrir
        AppCompatDelegate.setDefaultNightMode(AppPreferences(this).themeMode.nightMode)
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Em segundo plano o modelo (~1 GB) é o primeiro a sair; volta a carregar na próxima pergunta
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) LlmHolder.trimIfIdle()
    }
}
