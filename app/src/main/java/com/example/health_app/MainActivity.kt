package com.example.health_app

import android.content.Intent
import android.os.Bundle
import androidx.activity.OnBackPressedCallback
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import com.example.health_app.ui.BaseActivity
import com.google.android.material.navigation.NavigationBarView

/**
 * Tela principal: navegação entre Início, Estatísticas, Relatórios, Assistente e Ajustes.
 * NavigationBar em telas compactas e NavigationRail a partir de 600 dp (layout-w600dp).
 */
class MainActivity : BaseActivity() {

    private lateinit var nav: NavigationBarView
    private var current = R.id.nav_home

    private val backToHome = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            nav.selectedItemId = R.id.nav_home
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!AppPreferences(this).onboardingDone) {
            startActivity(Intent(this, OnboardingActivity::class.java))
            finish()
            return
        }
        setContentView(R.layout.activity_main)
        nav = findViewById(R.id.navigation)

        current = savedInstanceState?.getInt(KEY_TAB) ?: intent.getIntExtra(EXTRA_TAB, R.id.nav_home)
        show(current)
        nav.selectedItemId = current
        nav.setOnItemSelectedListener { item ->
            show(item.itemId)
            true
        }
        nav.setOnItemReselectedListener { item ->
            (supportFragmentManager.findFragmentByTag(tag(item.itemId)) as? ScrollableTab)?.scrollToTop()
        }
        onBackPressedDispatcher.addCallback(this, backToHome)
    }

    private fun tag(id: Int) = "tab_$id"

    private fun create(id: Int): Fragment = when (id) {
        R.id.nav_stats -> StatsFragment()
        R.id.nav_reports -> ReportsFragment()
        R.id.nav_assistant -> com.example.health_app.insights.AssistantFragment()
        R.id.nav_settings -> SettingsFragment()
        else -> HomeFragment()
    }

    /** Mantém as abas já abertas (show/hide) para preservar rolagem e estado. */
    private fun show(id: Int) {
        current = id
        val fm = supportFragmentManager
        val tx = fm.beginTransaction().setReorderingAllowed(true)
        for (tab in TABS) {
            val f = fm.findFragmentByTag(tag(tab))
            if (tab == id) {
                if (f == null) {
                    val created = create(tab)
                    tx.add(R.id.container, created, tag(tab))
                    tx.setMaxLifecycle(created, Lifecycle.State.RESUMED)
                } else {
                    tx.show(f).setMaxLifecycle(f, Lifecycle.State.RESUMED)
                }
            } else if (f != null) {
                // Aba oculta não fica RESUMED (para de atualizar sozinha)
                tx.hide(f).setMaxLifecycle(f, Lifecycle.State.STARTED)
            }
        }
        tx.commit()
        backToHome.isEnabled = id != R.id.nav_home
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_TAB, current)
    }

    companion object {
        const val EXTRA_TAB = "tab"
        private const val KEY_TAB = "selected_tab"
        private val TABS = listOf(R.id.nav_home, R.id.nav_stats, R.id.nav_reports, R.id.nav_assistant, R.id.nav_settings)
    }
}
