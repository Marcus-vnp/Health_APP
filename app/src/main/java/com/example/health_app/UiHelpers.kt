package com.example.health_app.ui

import android.content.Context
import android.view.View
import android.widget.TextView
import com.example.health_app.R
import com.example.health_app.data.LoadState
import java.time.Duration

fun formatDuration(d: Duration): String = "${d.toHours()}h ${d.toMinutes() % 60}min"

fun Context.renderLoading(status: TextView, content: View) {
    content.visibility = View.GONE
    status.visibility = View.VISIBLE
    status.text = getString(R.string.common_loading)
}

// Mostrar conteudo quando consegue capturar os dados, se nao fica null
fun <T> Context.renderState(
    state: LoadState<T>,
    status: TextView,
    content: View,
    emptyMessage: String,
    onData: (T) -> Unit
) {
    if (state is LoadState.Data) {
        status.visibility = View.GONE
        content.visibility = View.VISIBLE
        onData(state.value)
        return
    }
    content.visibility = View.GONE
    status.visibility = View.VISIBLE
    status.text = when (state) {
        LoadState.Loading -> getString(R.string.common_loading)
        LoadState.Empty -> emptyMessage
        LoadState.NoPermission -> getString(R.string.common_no_permission)
        is LoadState.Error -> getString(R.string.common_error, state.message)
        is LoadState.Data -> ""
    }
}
