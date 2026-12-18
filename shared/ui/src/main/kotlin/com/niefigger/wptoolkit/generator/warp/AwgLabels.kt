package com.niefigger.wptoolkit.generator.warp

import com.niefigger.wptoolkit.generator.proton.ProtonAwgSelection

internal fun awgText(en: String, ru: String) =
    if (java.util.Locale.getDefault().language == "ru") ru else en

internal fun awgModeLabel(mode: ProtonAwgSelection.Mode?) = when (mode) {
    null -> awgText("Manual", "Вручную")
    ProtonAwgSelection.Mode.ADAPTIVE -> awgText("Adaptive", "Адаптивный")
    ProtonAwgSelection.Mode.FIRST_VERIFIED -> awgText("First verified", "Первый проверенный")
    ProtonAwgSelection.Mode.LOWEST_LATENCY -> awgText("Lowest latency", "Минимальная задержка")
}
