package com.niefigger.wptoolkit.generator.warp

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.*
import com.niefigger.wptoolkit.generator.common.ConfigurationPreview
import com.niefigger.wptoolkit.generator.common.GeneratorActions
import com.niefigger.wptoolkit.generator.common.PaddingHeaderEditor
import com.niefigger.wptoolkit.generator.common.GeneratorNumberField
import com.niefigger.wptoolkit.generator.common.NetworkEditor
import com.niefigger.wptoolkit.generator.common.AwgAdvancedEditor
import com.niefigger.wptoolkit.generator.common.WireSockMaskingEditor
import com.niefigger.wptoolkit.generator.common.SignatureEditor
import com.niefigger.wptoolkit.generator.common.JunkPacketEditor
import com.niefigger.wptoolkit.generator.common.GeneratorCard
import com.niefigger.wptoolkit.generator.common.GeneratorChoice
import com.niefigger.wptoolkit.generator.common.GeneratorExpandable
import com.niefigger.wptoolkit.generator.common.GeneratorField
import com.niefigger.wptoolkit.generator.common.GeneratorHeader
import com.niefigger.wptoolkit.generator.common.GeneratorSectionTile
import com.niefigger.wptoolkit.generator.common.GeneratorTile
import com.niefigger.wptoolkit.generator.common.GeneratorToggle
import com.niefigger.wptoolkit.generator.proton.ProtonNativeAwg
import com.niefigger.wptoolkit.generator.proton.ProtonAwgSelection
import kotlin.random.Random
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Input
import androidx.compose.material.icons.filled.Settings
import kotlinx.coroutines.launch

@Composable
internal fun WarpScreen(model: WarpViewModel, onCopy: (String) -> Unit,
                        onSave: (WarpConfExporter.Output) -> Unit,
                        onImport: (String) -> Unit,
                        externalEditActions: Boolean = false,
                        onOpenLogs: () -> Unit) {
    val state by model.state.collectAsState()
    val s = state.settings
    val enabled = !state.busy
    val useExternalActions = externalEditActions && state.canShowEditActions
    val scrollState = rememberScrollState()
    val scope = rememberCoroutineScope()
    // Keep expansion state outside the conditional editor so it survives
    // transitions between generated output and settings.
    var advancedExpanded by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(scrollState).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        GeneratorHeader("WARP Generator", awgText("Generate a Cloudflare WARP configuration", "Создание конфигурации Cloudflare WARP"), Icons.Filled.Cloud)
        if (state.accountAddress != null) {
            Text(awgText("Using the existing WARP account. No new registration is needed.", "Используется существующий аккаунт WARP. Повторная регистрация не нужна."),
                style = MaterialTheme.typography.bodySmall)
        }
        if (state.output == null || state.busy) {
        GeneratorChoice(awgText("WARP Protocol", "Протокол WARP"), WarpViewModel.Protocol.entries, state.protocol,
            enabled && !state.resetRequested, model::protocol, Icons.Filled.Cloud) {
            if (it == WarpViewModel.Protocol.MASQUE) "MASQUE" else "WireGuard / AmneziaWG"
        }
        state.strategyProgress?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        if (state.protocol == WarpViewModel.Protocol.MASQUE) {
            val ms = state.masqueSettings
            GeneratorChoice(awgText("Config Format", "Формат конфигурации"), MasqueExporter.availableFormats, ms.format, enabled, { format ->
                val http = if (ms.http in MasqueExporter.allowedHttp(format)) ms.http else MasqueExporter.Http.H3
                model.masqueSettings(ms.copy(format = format, http = http))
            }, Icons.Filled.Description) { format -> when (format) {
                MasqueExporter.Format.NF_CORE -> "NF Core (.json)"
                MasqueExporter.Format.MIHOMO -> "Mihomo (.yaml)"
                MasqueExporter.Format.XRAY -> "Xray (.json)"
            } }
            GeneratorChoice(awgText("HTTP Transport", "Транспорт HTTP"), MasqueExporter.allowedHttp(ms.format), ms.http, enabled,
                { model.masqueSettings(ms.copy(http = it), selectHttp = true) }, Icons.Filled.Dns) { http -> when (http) {
                MasqueExporter.Http.H3 -> "HTTP/3 (QUIC)"
                MasqueExporter.Http.H2 -> "HTTP/2 (TCP)"
                MasqueExporter.Http.AUTO -> awgText("Auto (HTTP/3 → HTTP/2)", "Авто (HTTP/3 → HTTP/2)")
            } }
            MasqueEditor(model, state)
            Text(awgText("Exported configurations contain a private key. Keep it secret.", "В экспортируемой конфигурации есть приватный ключ. Не передавайте его другим людям."),
                style = MaterialTheme.typography.bodySmall)
        } else {
        GeneratorChoice(awgText("Config Format", "Формат конфигурации"), WarpGenerator.Format.entries, s.format, enabled,
                { model.settings(s.copy(format = it, nativeProfile = if (it == WarpGenerator.Format.AWG) s.nativeProfile else null)) }, Icons.Filled.Description, { format -> when (format) {
                    WarpGenerator.Format.AWG -> "AmneziaWG (.conf)"
                    WarpGenerator.Format.WIRESOCK -> "WireSock (.conf)"
                    WarpGenerator.Format.CLASH -> "Clash / Mihomo (.yaml)"
                    WarpGenerator.Format.XRAY -> "Xray (.json)"
                } })
        if (s.format == WarpGenerator.Format.AWG && model.canProbe) {
            GeneratorChoice(awgText("AWG selection", "Подбор AWG"),
                listOf<ProtonAwgSelection.Mode?>(null) + ProtonAwgSelection.Mode.entries,
                state.mode, enabled, model::mode, display = ::awgModeLabel)
            if (state.mode != null) awgConflict(s)?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        } else if (s.format == WarpGenerator.Format.AWG) {
            Text(awgText("Manual only. This build has no active probe.", "Только ручной режим. В сборке нет активной проверки."))
        }
        GeneratorChoice(awgText("Endpoint", "Адрес сервера"), WarpPresets.EndpointMode.entries, s.endpointMode, enabled,
                { model.settings(s.copy(endpointMode = it)) }, Icons.Filled.Dns)
            if (s.endpointMode == WarpPresets.EndpointMode.CUSTOM)
                GeneratorField(awgText("Custom endpoint", "Свой адрес сервера"), s.customEndpoint, enabled) { model.settings(s.copy(customEndpoint = it)) }
        GeneratorSectionTile(awgText("Advanced settings", "Дополнительно"), if (advancedExpanded) awgText("Hide advanced settings", "Скрыть параметры") else awgText("Show advanced settings", "Показать параметры"), Icons.Filled.Tune, enabled, advancedExpanded) { advancedExpanded = !advancedExpanded }
        GeneratorExpandable(advancedExpanded) {
        if (s.format == WarpGenerator.Format.AWG || s.format == WarpGenerator.Format.XRAY) {
            GeneratorCard(awgText("Configuration options", "Параметры конфигурации")) {
                if (s.format == WarpGenerator.Format.AWG) {
                    GeneratorChoice(awgText("I1 strategy", "Стратегия I1"), listOf<ProtonNativeAwg.Profile?>(null) + ProtonNativeAwg.Profile.entries,
                        s.nativeProfile, enabled, { model.settings(s.copy(nativeProfile = it)) },
                        display = { profile -> profile?.let { "NF Core · ${it.name}" } ?: awgText("Legacy preset", "Существующий шаблон") })
                    if (s.nativeProfile == null) {
                        GeneratorChoice(awgText("Variant", "Вариант"), WarpConfExporter.Variant.entries, s.variant, enabled,
                            { model.settings(s.copy(variant = it)) })
                    } else {
                        Text(awgText("NF Core AWG profile requires a compatible client. Not verified by this generator.", "Для профиля AWG от NF Core нужен совместимый клиент. Генератор не проверяет этот профиль."),
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (s.format == WarpGenerator.Format.XRAY ||
                    (s.nativeProfile != null && s.nativeProfile != ProtonNativeAwg.Profile.STUN) ||
                    (s.nativeProfile == null && s.variant == WarpConfExporter.Variant.DOMAIN))
                    GeneratorField(awgText("Domain", "Домен"), s.domain, enabled) { model.settings(s.copy(domain = it)) }
            }
        }
        val defaults = WarpConfigValidation.junk(emptyMap(), xray = s.format == WarpGenerator.Format.XRAY)
        JunkPacketEditor(s.noJunk, enabled,
            onToggle = { model.settings(s.copy(noJunk = it)) },
            onRandomize = {
                val min = Random.nextInt(1, 201)
                model.settings(s.copy(junkOverrides = mapOf(
                    "jc" to Random.nextInt(1, 101).toString(),
                    "jmin" to min.toString(), "jmax" to Random.nextInt(min + 1, 202).toString())))
            },
            onReset = { model.settings(s.copy(junkOverrides = emptyMap())) },
            preset = {
                val custom = s.junkOverrides.isNotEmpty()
                GeneratorChoice(awgText("Preset", "Шаблон"), listOf(false, true), custom, enabled, {
                    model.settings(s.copy(junkOverrides = if (it) defaults else emptyMap()))
                }, Icons.Filled.Description) {
                    if (it) "Custom" else "Jc ${defaults.getValue("jc")} · ${defaults.getValue("jmin")}–${defaults.getValue("jmax")}"
                }
            }) { label ->
                val key = label.lowercase(java.util.Locale.ROOT)
                GeneratorNumberField(label, s.junkOverrides[key]?.toIntOrNull() ?: defaults.getValue(key).toInt(),
                    enabled && s.junkOverrides.isNotEmpty()) {
                    model.settings(s.copy(junkOverrides = s.junkOverrides + (key to it.toString())))
                }
            }
        if (!s.noJunk && s.format != WarpGenerator.Format.XRAY) {
            PaddingHeaderEditor(s.paddingHeaders, enabled, preserveSource = false) {
                model.settings(s.copy(paddingHeaders = it))
            }
        }
        if (s.format == WarpGenerator.Format.WIRESOCK) {
            WireSockMaskingEditor(s.domain, s.wireSockIp, s.wireSockIb, enabled,
                listOf("QUIC", "DNS"), listOf("Chrome", "Firefox", "cURL"),
                { model.settings(s.copy(domain = it)) }, { model.settings(s.copy(wireSockIp = it)) },
                { model.settings(s.copy(wireSockIb = it)) })
        } else if (s.nativeProfile != null) {
            GeneratorCard(awgText("Protocol masking (I1–I5)", "Маскировка протокола (I1–I5)")) {
                if (s.i.first().isNotBlank()) {
                    Text(awgText("Clear the manual I1 before using the NF Core strategy.", "Для стратегии NF Core очистите заданное вручную значение I1."), color = MaterialTheme.colorScheme.error)
                    TextButton(enabled = enabled, onClick = {
                        model.settings(s.copy(i = s.i.toMutableList().apply { set(0, "") }))
                    }) { Text(awgText("Clear I1", "Очистить I1")) }
                } else {
                    Text(awgText("I1 is generated by NF Core. Optional I2–I5 are preserved.", "Ядро NF Core формирует I1 и сохраняет ручные значения I2–I5."), style = MaterialTheme.typography.bodySmall)
                }
                (1..4).forEach { n ->
                    GeneratorField("I${n + 1}", s.i[n], enabled, false) { value ->
                        model.settings(s.copy(i = s.i.toMutableList().apply { set(n, value) }))
                    }
                }
            }
        } else {
            SignatureEditor(s.i, s.format == WarpGenerator.Format.XRAY, enabled,
                "Empty fields use the selected variant or bundled packet.",
                { model.settings(s.copy(i = it)) })
        }
        if (s.format == WarpGenerator.Format.AWG || s.format == WarpGenerator.Format.CLASH) {
            AwgAdvancedEditor(s.awg3Enabled, s.awg3, enabled,
                { model.settings(s.copy(awg3Enabled = it)) }, { model.settings(s.copy(awg3 = it)) },
                onRandomize = {
                    fun range(a: Int, b: Int, c: Int, d: Int) = "${Random.nextInt(a, b + 1)}-${Random.nextInt(c, d + 1)}"
                    model.settings(s.copy(awg3 = mapOf(
                        "ContentPaddingAddition" to range(5,49,50,110),
                        "MaxHandshakeAttempts" to range(5,24,25,40),
                        "KeepaliveTimeout" to range(5,10,11,25),
                        "RejectAfterTime" to range(50,99,100,200),
                        "RekeyAfterTime" to range(50,99,100,150),
                        "RekeyTimeout" to range(3,9,10,15))))
                }) {
                    GeneratorToggle("AWG 3.1", s.awg31Enabled, enabled) { model.settings(s.copy(awg31Enabled = it)) }
                    if (s.awg31Enabled) {
                        GeneratorToggle(awgText("Random trailers", "Случайные окончания пакетов"), s.randomTrailers, enabled) { model.settings(s.copy(randomTrailers = it)) }
                        Text(awgText("Requires matching server support. Leave off for standard WARP servers.", "Требуется поддержка сервера. Для стандартных серверов WARP оставьте выключенным."),
                            style = MaterialTheme.typography.bodySmall)
                        GeneratorToggle(awgText("Disable cookies", "Отключить cookies"), s.disableCookies, enabled) { model.settings(s.copy(disableCookies = it)) }
                        Text(awgText("Disables local handshake flood protection.", "Отключает локальную защиту от чрезмерного числа подключений."), style = MaterialTheme.typography.bodySmall)
                    }
                }
        }
        NetworkEditor(s.mtu, s.keepalive, enabled, preserveSource = false,
            onMtu = { it?.let { n -> model.settings(s.copy(mtu = n)) } },
            onKeepalive = { model.settings(s.copy(keepalive = it)) },
            beforeMtu = {
                GeneratorChoice("DNS", model.presets.dns.map { it.id }, s.dnsId, enabled,
                    { model.settings(s.copy(dnsId = it)) },
                    display = { id -> model.presets.dns.first { it.id == id }.label })
            },
            beforeKeepalive = {
                GeneratorToggle("IPv6", s.ipv6, enabled) { model.settings(s.copy(ipv6 = it)) }
            })
        if (s.format == WarpGenerator.Format.AWG || s.format == WarpGenerator.Format.WIRESOCK) {
            var expanded by remember { mutableStateOf(false) }
            GeneratorCard(awgText("Split tunneling", "Раздельное туннелирование")) {
                GeneratorToggle(awgText("Exclude LAN", "Исключить локальную сеть"), s.excludeLan, enabled) {
                    model.settings(s.copy(excludeLan = it, sites = if (it) emptySet() else s.sites))
                }
                TextButton(onClick = { expanded = !expanded }) { Text(awgText("Select services (${s.sites.size})", "Выбрать сервисы (${s.sites.size})")) }
                if (expanded) model.presets.siteNames.forEach { (id, name) ->
                    GeneratorToggle(name, id in s.sites, enabled && !s.excludeLan) {
                        model.settings(s.copy(sites = if (it) s.sites + id else s.sites - id))
                    }
                }
            }
        }
        }
        }
        if (state.busy) {
            if (!useExternalActions) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                OutlinedButton(onClick = model::cancel) { Text(awgText("Cancel", "Отмена")) }
            }
        } else if (!useExternalActions) Button(onClick = model::generate, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
            Icon(Icons.Filled.PlayArrow, null)
            Spacer(Modifier.width(8.dp))
            Text(if (state.accountAddress == null) awgText("Generate Configuration", "Создать конфигурацию") else awgText("Apply Configuration", "Применить конфигурацию"))
        }
        }
        if (!useExternalActions) state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        state.output?.let { output ->
            Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.tertiaryContainer) {
                Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.CheckCircle, null); Spacer(Modifier.width(12.dp)); Column(Modifier.weight(1f)) { Text(awgText("Configuration generated", "Конфигурация создана"), style = MaterialTheme.typography.titleMedium); Text(if (state.verification != null || state.result?.ms != null) awgText("Verified", "Проверено") else awgText("Not tested", "Без проверки")) }
                }
            }
            OutlinedButton(onClick = onOpenLogs, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Filled.List, null); Spacer(Modifier.width(8.dp)); Text(awgText("View logs", "Открыть журнал"))
            }
            if (state.protocol == WarpViewModel.Protocol.MASQUE) MasqueSummary(state)
            GeneratorCard(awgText("Configuration", "Конфигурация")) {
                Text(output.fileName)
                state.verification?.let { Text(awgText("Verified", "Проверено") + " · " + it) }
                var revealKey by remember(output) { mutableStateOf(false) }
                GeneratorToggle(awgText("Show private key", "Показать приватный ключ"), revealKey, true) { revealKey = it }
                ConfigurationPreview(output.previewText(revealKey))
                Text(awgText("Copy and Save include the private key. Do not share generated configurations publicly.", "При копировании и сохранении в файл попадёт приватный ключ. Не публикуйте конфигурацию."),
                    style = MaterialTheme.typography.bodySmall)
                GeneratorActions {
                    FilledTonalButton(onClick = { onCopy(output.text) }) { Icon(Icons.Filled.ContentCopy, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text(awgText("Copy", "Копировать")) }
                    FilledTonalButton(onClick = { onSave(output) }) { Icon(Icons.Filled.FileDownload, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text(awgText("Save", "Сохранить")) }
                    if (state.protocol == WarpViewModel.Protocol.WIREGUARD &&
                        (s.format == WarpGenerator.Format.AWG || s.format == WarpGenerator.Format.WIRESOCK))
                        FilledTonalButton(onClick = { onImport(output.text) }) { Icon(Icons.AutoMirrored.Filled.Input, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text(awgText("Share", "Поделиться")) }
                }
            }
            OutlinedButton(onClick = {
                advancedExpanded = true
                model.editConfiguration()
                scope.launch { scrollState.animateScrollTo(0) }
            }, modifier = Modifier.fillMaxWidth()) {
                Text(awgText("Edit configuration", "Редактировать конфигурацию"))
            }
            OutlinedButton(onClick = model::regenerate, modifier = Modifier.fillMaxWidth()) {
                Text(awgText("Regenerate configuration", "Создать заново"))
            }
        }
        if ((state.accountAddress != null || state.rememberAccount) && enabled && !useExternalActions) {
            OutlinedButton(onClick = model::requestResetAccount, modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                Text(awgText("Reset account", "Сбросить аккаунт"))
            }
        }
    }
    if (state.resetRequested) {
        AlertDialog(
            onDismissRequest = model::dismissResetAccount,
            title = { Text(awgText("Reset account?", "Сбросить аккаунт?")) },
            text = { Text(awgText("The current WARP account and generated configuration will be cleared from this app. Your editor settings and previously saved files will be kept. The next generation will register a new account.", "Приложение удалит текущий аккаунт WARP и созданную конфигурацию. Настройки редактора и сохранённые файлы останутся. При следующей генерации будет зарегистрирован новый аккаунт.")) },
            confirmButton = {
                TextButton(onClick = model::confirmResetAccount,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                    Text(awgText("Reset account", "Сбросить аккаунт"))
                }
            },
            dismissButton = {
                TextButton(onClick = model::dismissResetAccount) { Text(awgText("Cancel", "Отмена")) }
            }
        )
    }
}

