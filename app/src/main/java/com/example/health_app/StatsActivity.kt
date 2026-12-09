package com.example.health_app

import android.content.Intent
import android.os.Bundle
import android.widget.Button
import androidx.appcompat.app.AppCompatActivity
import com.example.health_app.ui.setupToolbar

class StatsActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_stats)
        setupToolbar()

        open(R.id.btnSteps, StepsActivity::class.java)
        open(R.id.btnHeartRate, HeartRateActivity::class.java)
        open(R.id.btnSleep, SleepActivity::class.java)
    }

    private fun open(buttonId: Int, target: Class<*>) {
        findViewById<Button>(buttonId).setOnClickListener {
            startActivity(Intent(this, target))
        }
    }
}
