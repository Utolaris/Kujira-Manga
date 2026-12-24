package com.par9uet.jm.ui.viewModel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.par9uet.jm.core.ToastManager
import com.par9uet.jm.core.model.RemoteSetting
import com.par9uet.jm.core.model.defaultImageSources
import com.par9uet.jm.core.network.NetWorkResult
import com.par9uet.jm.network.RemoteConfigManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class ImageSourceState(config: RemoteSetting, val switching: Boolean) {
    val sources = config.sources.ifEmpty { defaultImageSources }
    val selected = config.sourceId
    val title = if (switching) "切换中…" else sources.firstOrNull { it.id == selected }?.title ?: "图源 $selected"
}

internal class ImageSourceViewModel(
    private val manager: RemoteConfigManager,
    private val toast: ToastManager,
) : ViewModel() {
    private val switching = MutableStateFlow(false)
    val state = combine(manager.config, switching, ::ImageSourceState)
        .stateIn(viewModelScope, SharingStarted.Eagerly, ImageSourceState(manager.config.value, false))

    fun select(id: Int) {
        val source = state.value.sources.firstOrNull { it.id == id } ?: return
        if (!switching.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                when (val result = withContext(Dispatchers.IO) { manager.select(id) }) {
                    is NetWorkResult.Error -> toast.showAsync(result.message.ifBlank { "切换图源失败" })
                    is NetWorkResult.Success -> toast.showAsync("已选择" + source.title)
                }
            } finally {
                switching.value = false
            }
        }
    }
}
