package com.example.health_app

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import com.example.health_app.databinding.FragmentStatsBinding
import com.example.health_app.ui.set

/** Lista de indicadores com período e descrição; cada linha abre o detalhe. */
class StatsFragment : Fragment() {

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val b = FragmentStatsBinding.inflate(inflater, container, false)
        val ctx = requireContext()
        fun open(c: Class<*>) = { startActivity(Intent(ctx, c)) }

        b.rowSteps.set(R.drawable.ic_steps, ctx.getColor(R.color.hc_activity),
            getString(R.string.steps_title), getString(R.string.stats_steps_desc), open(StepsActivity::class.java))
        b.rowHeart.set(R.drawable.ic_heart, ctx.getColor(R.color.hc_heart),
            getString(R.string.hr_title), getString(R.string.stats_hr_desc), open(HeartRateActivity::class.java))
        b.rowSleep.set(R.drawable.ic_sleep, ctx.getColor(R.color.hc_sleep),
            getString(R.string.sleep_title), getString(R.string.stats_sleep_desc), open(SleepActivity::class.java))
        b.rowOxygen.set(R.drawable.ic_oxygen, ctx.getColor(R.color.hc_oxygen),
            getString(R.string.oxygen_title), getString(R.string.stats_oxygen_desc), open(OxygenActivity::class.java))
        return b.root
    }
}
