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

internal fun awgConflict(s: WarpGenerator.Settings): String? = when {
    !s.ipv6 -> awgText("Enable IPv6 for verification.", "Для проверки включите IPv6.")
    s.excludeLan || s.sites.isNotEmpty() -> awgText("Remove split routes or use Manual.", "Уберите исключения маршрутов или выберите ручной режим.")
    s.endpointMode != WarpPresets.EndpointMode.RANDOM -> awgText("Choose a random endpoint or use Manual.", "Выберите случайный адрес или ручной режим.")
    s.nativeProfile != null || s.domain.isNotBlank() || s.i.any { it.isNotBlank() } ->
        awgText("Custom signatures, domains and profiles require Manual.", "Собственные сигнатуры, домены и профили требуют ручного режима.")
    s.awg3Enabled -> awgText("AWG 3 ranges require Manual.", "Диапазоны AWG 3 требуют ручного режима.")
    s.awg31Enabled && (s.randomTrailers || s.disableCookies) ->
        awgText("Disable RandomTrailers and DisableCookies or use Manual.", "Отключите RandomTrailers и DisableCookies или выберите ручной режим.")
    else -> null
}

internal fun masqueStage(stage: MasqueStage) = when (stage) {
    MasqueStage.PROBE -> awgText("Tunnel · DNS · HTTPS", "Туннель · DNS · HTTPS")
    MasqueStage.CONFIG -> awgText("Invalid configuration", "Неверная конфигурация")
    MasqueStage.TLS -> awgText("TLS failure", "Ошибка TLS")
    MasqueStage.CONNECT_IP -> awgText("CONNECT-IP failed", "Ошибка CONNECT-IP")
    MasqueStage.DNS -> awgText("DNS failed", "Ошибка DNS")
    MasqueStage.HTTPS -> awgText("HTTPS failed", "Ошибка HTTPS")
    MasqueStage.TIMEOUT -> awgText("Time limit", "Тайм-аут")
    MasqueStage.NETWORK_CHANGED -> awgText("Network changed", "Сеть сменилась")
    MasqueStage.CONNECTION -> awgText("Connection failed", "Ошибка соединения")
    MasqueStage.EXHAUSTED -> awgText("No verified candidate", "Нет проверенного варианта")
    MasqueStage.CANCELLED -> awgText("Cancelled", "Отменено")
    MasqueStage.CACHE -> awgText("Rechecking cached settings", "Повторная проверка из кэша")
    MasqueStage.VERIFIED, MasqueStage.SELECTED -> awgText("Verified", "Проверено")
    MasqueStage.CREATED -> awgText("Not tested", "Без проверки")
    MasqueStage.START, MasqueStage.CANDIDATE -> awgText("Preparing", "Подготовка")
    MasqueStage.RELEASE -> awgText("Closing", "Закрытие")
}
