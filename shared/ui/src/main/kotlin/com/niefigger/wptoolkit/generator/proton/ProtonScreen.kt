package com.niefigger.wptoolkit.generator.proton

import com.niefigger.wptoolkit.generator.warp.awgText
import com.niefigger.wptoolkit.generator.warp.awgModeLabel
import com.niefigger.wptoolkit.generator.warp.MasqueExporter
import androidx.compose.foundation.layout.*
import com.niefigger.wptoolkit.generator.common.GeneratorField
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Input
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import com.niefigger.wptoolkit.generator.common.ConfigurationPreview
import com.niefigger.wptoolkit.generator.common.GeneratorActions
import com.niefigger.wptoolkit.generator.common.PaddingHeaderEditor
import com.niefigger.wptoolkit.generator.common.NetworkEditor
import com.niefigger.wptoolkit.generator.common.GeneratorNumberField
import com.niefigger.wptoolkit.generator.common.AwgAdvancedEditor
import com.niefigger.wptoolkit.generator.common.WireSockMaskingEditor
import com.niefigger.wptoolkit.generator.common.SignatureEditor
import com.niefigger.wptoolkit.generator.common.JunkPacketEditor
import com.niefigger.wptoolkit.generator.common.GeneratorCard
import com.niefigger.wptoolkit.generator.common.GeneratorChoice
import com.niefigger.wptoolkit.generator.common.GeneratorExpandable
import com.niefigger.wptoolkit.generator.common.GeneratorHeader
import com.niefigger.wptoolkit.generator.common.GeneratorSectionTile
import com.niefigger.wptoolkit.generator.common.GeneratorToggle
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.niefigger.wptoolkit.generator.proton.ProtonConfExporter as Conf
import kotlinx.coroutines.CoroutineScope

@Composable
internal fun ProtonScreen(
    presets: ProtonPresets,
    state: ProtonScreenState,
    onPick: () -> Unit,
    onCopy: (String) -> Unit,
    onSave: (List<Conf.Output>) -> Unit,
    onImport: (String) -> Unit,
    externalEditActions: Boolean = false,
    onPickCatalog: () -> Unit = {},
    scope: CoroutineScope,
    onOpenLogs: () -> Unit
) {
    var paste by remember { mutableStateOf(false) }
    var domainDialog by remember { mutableStateOf(false) }
    // Shared operation state drives both editor and platform action panel.
    val busy = state.busy
    val s = state.options
    val sources = state.sources
    val advanced = state.advanced
    fun change(next: Conf.Options) = state.change(next)
    val batch = state.result
    val reset = state::requestReset
    if (batch != null && batch.outputs.isNotEmpty()) {
        ProtonResults(batch, s.format, state.nativeTransport != null, state.overMasque, state.probeResult, state.selectedAwg, state.standaloneVerification, onCopy, onSave, onImport, state::editConfiguration, reset, onOpenLogs, state.diagnosticLines.isNotEmpty())
    } else {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        GeneratorHeader("ProtonVPN Converter", awgText("Convert Proton WireGuard configurations", "Преобразование конфигураций Proton WireGuard"), Icons.Filled.Security)
        GeneratorCard(awgText("Source configuration", "Исходная конфигурация"), Icons.Filled.FolderOpen) {
            GeneratorActions {
                FilledTonalButton(onClick = onPick, enabled = !busy) { Icon(Icons.Filled.FolderOpen, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text(awgText("Select files", "Выбрать файлы")) }
                OutlinedButton(onClick = { paste = true }, enabled = !busy) { Icon(Icons.Filled.ContentPaste, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text(awgText("Paste text", "Вставить текст")) }
            }
            if (sources.isEmpty()) Text(awgText("No configuration files selected", "Файлы конфигурации не выбраны"), style = MaterialTheme.typography.bodySmall)
            sources.forEachIndexed { index, source ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(source.name, Modifier.weight(1f))
                    TextButton(onClick = { state.updateSources(sources.filterIndexed { i, _ -> i != index }) }, enabled = !busy) { Text(awgText("Remove", "Убрать")) }
                }
            }
        }
        GeneratorCard("Native NF Core", Icons.Filled.Dns) {
            GeneratorToggle(awgText("Native Proton export", "Нативный экспорт Proton"), state.nativeTransport != null, !busy) {
                state.selectNativeTransport(if (it) ProtonEndpointCatalog.Transport.UDP else null)
            }
            if (state.nativeTransport != null) {
                FilledTonalButton(onClick = onPickCatalog, enabled = !busy) {
                    Text("Select catalog JSON")
                }
                Text("Catalog records: ${state.catalog.size}", style = MaterialTheme.typography.bodySmall)
                if (state.catalog.isNotEmpty()) TextButton(onClick = state::clearCatalog, enabled = !busy) {
                    Text(awgText("Remove", "Убрать"))
                }
                GeneratorChoice("Transport", ProtonEndpointCatalog.Transport.values().toList(),
                    state.nativeTransport ?: ProtonEndpointCatalog.Transport.UDP, !busy, state::selectNativeTransport, Icons.Filled.Dns) {
                    when (it) {
                        ProtonEndpointCatalog.Transport.UDP -> "WireGuard UDP"
                        ProtonEndpointCatalog.Transport.TCP -> "Proton TCP"
                        ProtonEndpointCatalog.Transport.TCP_BYEDPI -> "Proton TCP + ByeDPI (S14 Preview)"
                        ProtonEndpointCatalog.Transport.STEALTH -> "Proton Stealth"
                    }
                }
                if (state.nativeTransport == ProtonEndpointCatalog.Transport.TCP_BYEDPI) {
                    GeneratorChoice(awgText("TCP strategy", "Стратегия TCP"), listOf("baseline", "split", "split_multi", "adaptive"),
                        state.tcpStrategy, !busy, state::changeTcpStrategy, Icons.Filled.Dns) { it }
                }
                if (state.nativeTransport == ProtonEndpointCatalog.Transport.UDP) {
                    GeneratorToggle("Proton over WARP", state.overMasque, !busy, state::selectOverMasque)
                    if (state.overMasque) {
                        Text("One Proton configuration. WARP is registered on conversion and reused during this session.", style = MaterialTheme.typography.bodySmall)
                        if (state.canUseAwg) GeneratorToggle(awgText("Use WARP AmneziaWG (UDP)", "Использовать WARP AmneziaWG (UDP)"), state.warpAwg, !busy, state::selectWarpAwg)
                        if (state.warpAwg) {
                            Text("Requires UDP and a compatible WARP endpoint.", style = MaterialTheme.typography.bodySmall)
                            state.awgAttempt?.let { (index, total) -> Text(awgText("Testing preset $index of up to $total", "Проверка профиля $index из $total")) }
                        }
                        val verification = if (!state.verifyChain) awgText("Connectivity not verified", "Подключение не проверено") else if (state.warpAwg && state.autoSelectAwg)
                            awgText("Verification enabled", "Проверка включена") + " · " + awgModeLabel(state.awgSelectionMode) else awgText("Connectivity verification enabled", "Проверка подключения включена")
                        Text(verification, style = MaterialTheme.typography.bodySmall,
                            color = if (state.verifyChain) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
                        if (!state.warpAwg) GeneratorChoice("HTTP transport", MasqueExporter.Http.entries, state.masqueHttp,
                            !busy, state::changeMasqueHttp, Icons.Filled.Dns) { http -> when (http) {
                                MasqueExporter.Http.H2 -> "HTTP/2 (TCP)"
                                MasqueExporter.Http.H3 -> "HTTP/3 (QUIC)"
                                MasqueExporter.Http.AUTO -> "Auto (HTTP/3 → HTTP/2)"
                            } }
                    }
                }
                if (state.manualTcpMode) {
                    FilledTonalButton(onClick = { state.findTcpEndpoint(scope) }, enabled = state.canLookupTcp) {
                        Text(awgText("Find TCP endpoint via Proton","Найти TCP-эндпоинт через Proton"))
                    }
                    state.tcpLookupResult?.let { lookup ->
                        val message = when (lookup.status) {
                            ProtonTcpEndpointLookup.Status.FOUND -> awgText("Endpoint matched by IP and public key. Connectivity not verified.","Эндпоинт сопоставлен по IP и публичному ключу. Подключение не проверено.")
                            ProtonTcpEndpointLookup.Status.PORTS_UNAVAILABLE -> awgText("TCP IP found; Proton did not provide ports. Enter a known TCP port manually.","TCP IP найден, но Proton не предоставил порты. Укажите известный TCP-порт вручную.")
                            ProtonTcpEndpointLookup.Status.NO_MATCH -> awgText("No matching Proton server in this catalog. Use a known endpoint manually.","Соответствующий сервер Proton не найден. Укажите известный эндпоинт вручную.")
                            ProtonTcpEndpointLookup.Status.AMBIGUOUS -> awgText("Multiple matching endpoints; automatic selection stopped.","Найдено несколько эндпоинтов; автоподбор остановлен.")
                            ProtonTcpEndpointLookup.Status.OFFLINE -> awgText("Server is marked offline.","Сервер отмечен как недоступный.")
                            ProtonTcpEndpointLookup.Status.INVALID -> awgText("Invalid config or TCP metadata. No endpoint selected.","Некорректный конфиг или TCP-метаданные. Эндпоинт не выбран.")
                            ProtonTcpEndpointLookup.Status.ACCESS_DENIED -> awgText("Proton API rejected the request. See logs; manual entry and catalog import are available.","Proton API отклонил запрос. Подробности в логах; доступны ручной ввод и импорт каталога.")
                            ProtonTcpEndpointLookup.Status.GUEST_REJECTED_2064 -> awgText("Proton rejected the guest session (API 2064). The reason is not confirmed. Account login is not available in this Preview; use a verified TCP endpoint or catalog.","Proton отклонил гостевую сессию (API 2064). Причина не подтверждена. Вход в аккаунт в этой Preview недоступен; используйте проверенный TCP-эндпоинт или каталог.")
                            ProtonTcpEndpointLookup.Status.UNAVAILABLE -> awgText("Proton API lookup failed. See logs; manual entry and catalog import remain available.","Поиск через Proton API не удался. Подробности в логах; доступны ручной ввод и импорт каталога.")
                        }
                        Text(message, style = MaterialTheme.typography.bodySmall)
                        if (lookup.status != ProtonTcpEndpointLookup.Status.FOUND && lookup.trace.isNotEmpty()) {
                            lookup.trace.lastOrNull { it.kind != ProtonTcpEndpointLookup.Kind.OK }?.let {
                                Text(it.line(), style = MaterialTheme.typography.bodySmall)
                            }
                            TextButton(onClick = onOpenLogs) { Text(awgText("View logs", "Логи")) }
                        }
                        if (lookup.cached) Text(awgText("Cached metadata (up to 15 minutes).","Метаданные из кеша (до 15 минут)."), style = MaterialTheme.typography.bodySmall)
                        if (lookup.ports.isNotEmpty()) {
                            Text(awgText("Ports reported by Proton: ", "Порты из API Proton: ") + lookup.ports.joinToString(", "), style = MaterialTheme.typography.bodySmall)
                        }
                        if (lookup.host != null) TextButton(onClick = state::useManualTcpEndpoint, enabled = !busy) {
                            Text(awgText("Use manual endpoint","Указать эндпоинт вручную"))
                        }
                    }
                    OutlinedTextField(state.nativeHost, state::changeNativeHost, Modifier.fillMaxWidth(),
                        enabled = !busy, singleLine = true, label = { Text(awgText("TCP endpoint IP", "IP TCP-сервера")) })
                    OutlinedTextField(state.nativePort, state::changeNativePort, Modifier.fillMaxWidth(),
                        enabled = !busy, singleLine = true, label = { Text(awgText("TCP port (required)", "TCP-порт (обязательно)")) })
                    Text(awgText("Catalog optional. Enter a known TCP IP and port; UDP values are not assumed to support TCP.", "Каталог необязателен. Укажите известные IP и порт TCP; поддержка TCP адресом UDP не предполагается."), style = MaterialTheme.typography.bodySmall)
                    if (!state.manualTcpEndpointValid || sources.size != 1) {
                        Text(awgText("Select one .conf and enter a valid IP and TCP port (1–65535).", "Выберите один .conf и укажите корректный IP и TCP-порт (1–65535)."), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error)
                    }
                } else {
                    OutlinedTextField(state.nativePort, state::changeNativePort, Modifier.fillMaxWidth(),
                        enabled = !busy, singleLine = true, label = { Text(if (state.overMasque && state.catalog.isEmpty()) "Proton port (blank = original port)" else "Port (optional if catalog has one)") })
                    Text(if (state.overMasque) "Catalog is optional for Proton over WARP. Without it the original WireGuard endpoint and port are used. A supplied catalog must match the profile." else "Select .conf files and a decoded catalog JSON. Choose a port if the catalog does not specify a single port. DNS is exported in a config fragment.",
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (state.nativeTransport == null) {
        GeneratorChoice(awgText("Config Format", "Формат конфигурации"), Conf.Format.entries, s.format, !busy, { change(presets.selectFormat(s, it)) }, Icons.Filled.Description) {
                when (it) {
                    Conf.Format.NF_AWG -> "NF Core AWG (.conf)"
                    Conf.Format.AWG -> "AmneziaWG (.conf)"
                    Conf.Format.WIRESOCK -> "WireSock (.conf)"
                    Conf.Format.CLASH -> "Clash / Mihomo (.yaml)"
                    Conf.Format.XRAY -> "Xray (.json)"
                }
            }
        if (s.format == Conf.Format.NF_AWG) {
            GeneratorCard("NF Core AWG") {
                GeneratorChoice(awgText("Selection mode", "Режим подбора"),
                    listOf<ProtonAwgSelection.Mode?>(null) + ProtonAwgSelection.Mode.entries,
                    s.nfMode, !busy && state.canVerifyChain, { change(s.copy(nfMode = it)) },
                    display = ::awgModeLabel)
                if (!state.canVerifyChain) Text(awgText("Automatic modes require NF Probe Lite.",
                    "Для автоподбора нужен NF Probe Lite."))
                if (s.nfMode == null) {
                    GeneratorChoice(awgText("Native profile", "Нативный профиль"),
                        listOf<ProtonNativeAwg.Profile?>(null) + ProtonNativeAwg.Profile.entries,
                        s.nfProfile, !busy, { change(s.copy(nfProfile = it)) },
                        display = { when (it) {
                            ProtonNativeAwg.Profile.CHROME -> "Chrome QUIC"
                            ProtonNativeAwg.Profile.FIREFOX -> "Firefox QUIC"
                            null -> awgText("From file or QUIC", "Из файла или QUIC")
                            else -> it.name
                        } })
                } else {
                    Text(awgText("Select one file with a numeric peer, DNS and a default route. Up to 20 attempts. Blank domain may use the bundled catalog; explicit or imported domain is kept.",
                        "Выберите один файл с IP-адресом сервера, DNS и маршрутом по умолчанию. До 20 попыток. Если домен не задан, используется каталог; заданный или импортированный домен сохраняется."))
                    state.awgAttempt?.let { (i, n) -> Text(awgText("Testing $i of $n", "Проверка $i из $n")) }
                }
                if (s.nfMode != null || s.nfProfile != ProtonNativeAwg.Profile.STUN)
                    GeneratorField(awgText("Domain (blank = source or apteka.ru)", "Домен (пусто = из файла или apteka.ru)"),
                        s.nfDomain, !busy) { change(s.copy(nfDomain = it)) }
                Text(awgText("Keeps the Proton server and port. Explicit I1 is incompatible.",
                    "Сервер и порт Proton сохраняются. Явный I1 несовместим."))
                GeneratorToggle(awgText("Generate extra CPS I2–I5", "Генерировать дополнительные CPS I2–I5"),
                    s.nfCpsOverride, !busy) { change(s.copy(nfCpsOverride = it)) }
                if (s.nfCpsOverride) {
                    Text(awgText("Replaces imported I2–I5 for this conversion. Experimental; not a verified masking strategy.",
                        "Заменяет импортированные I2–I5 при этой конвертации. Экспериментальная функция."))
                    GeneratorChoice(awgText("Packet count", "Число пакетов"), (1..4).toList(),
                        s.nfCpsSizes.size, !busy, { count ->
                            change(s.copy(nfCpsSizes = List(count) { s.nfCpsSizes.getOrElse(it) { 32 } }))
                        }, Icons.Filled.Description) { it.toString() }
                    s.nfCpsSizes.forEachIndexed { index, size ->
                        GeneratorNumberField(awgText("I${index + 2} size (bytes)", "Размер I${index + 2} (байты)"),
                            size, !busy) { value ->
                            change(s.copy(nfCpsSizes = s.nfCpsSizes.toMutableList().apply { set(index, value) }))
                        }
                    }
                    Text(awgText("Allowed size: 1–512 bytes.", "Допустимый размер: 1–512 байт."))
                    TextButton(onClick = { change(presets.randomCps(s)) }, enabled = !busy) {
                        Text(awgText("Randomize sizes", "Случайные размеры"))
                    }
                } else Text(awgText("I2–I5 are preserved from the source.", "I2–I5 сохраняются из исходного файла."))
                GeneratorToggle(awgText("Override junk packets", "Настроить мусорные пакеты"),
                    s.nfJunkOverride, !busy) { change(s.copy(nfJunkOverride = it)) }
                if (s.nfJunkOverride) {
                    GeneratorToggle(awgText("Disable junk packets", "Отключить мусорные пакеты"),
                        s.noJunk, !busy) { change(s.copy(noJunk = it)) }
                    if (!s.noJunk) {
                        GeneratorChoice(awgText("Preset", "Профиль"), Conf.Junk.entries, s.junk, !busy,
                            { change(s.copy(junk = it)) }, Icons.Filled.Description) { it.name }
                        val values = when (s.junk) {
                            Conf.Junk.LIGHT -> listOf(3, 1, 3)
                            Conf.Junk.HEAVY -> listOf(30, 10, 30)
                            Conf.Junk.CUSTOM -> listOf(s.jc, s.jmin, s.jmax)
                        }
                        listOf("Jc", "Jmin", "Jmax").forEachIndexed { index, label ->
                            GeneratorNumberField(label, values[index], !busy && s.junk == Conf.Junk.CUSTOM) { value ->
                                change(when (index) {
                                    0 -> s.copy(jc = value)
                                    1 -> s.copy(jmin = value)
                                    else -> s.copy(jmax = value)
                                })
                            }
                        }
                        TextButton(onClick = { change(presets.randomJunk(s)) }, enabled = !busy) {
                            Text(awgText("Randomize", "Случайные значения"))
                        }
                    }
                } else Text(awgText("Junk settings are preserved from the source.",
                    "Мусорные пакеты сохраняются из исходного файла."))
                AwgAdvancedEditor(s.awg3, s.ranges, !busy,
                    { change(s.copy(awg3 = it)) }, { change(s.copy(ranges = it)) },
                    onRandomize = { change(presets.randomAwg3(s)) },
                    note = awgText("AWG 3.0 overrides are experimental; server compatibility is not guaranteed. When off, source ranges are preserved.",
                        "Параметры AWG 3.0 экспериментальные. Совместимость с сервером не гарантируется. Если выключено, диапазоны исходного файла сохраняются.")) {
                    Text(awgText("AWG 3.1 is not supported in this mode.", "AWG 3.1 не поддерживается в этом режиме."))
                }
                if (state.diagnosticLines.isNotEmpty()) TextButton(onClick = onOpenLogs) {
                    Text(awgText("View diagnostics", "Открыть диагностику"))
                }
            }
        } else {
        GeneratorChoice("Endpoint", (listOf<Int?>(null) + Conf.ports + listOfNotNull(s.port)).distinct(), s.port, !busy, { change(s.copy(port = it)) }, Icons.Filled.Dns) {
            it?.let { port -> "Port: $port" } ?: "Original port"
        }
        if (state.canRestoreResult) {
            Text("Imported files are retained. Apply your changes or return to the last generated configuration.",
                style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = state::restoreResult, modifier = Modifier.fillMaxWidth()) {
                Text("Return to generated configuration")
            }
        }
        GeneratorSectionTile("Advanced settings", if (advanced) "Hide advanced settings" else "Show advanced settings", Icons.Filled.Tune, !busy, advanced) { state.advanced = !advanced }
        GeneratorExpandable(advanced) {
            val defaultJunk = if (s.format == Conf.Format.XRAY) Conf.Junk.CUSTOM else Conf.Junk.LIGHT
            val effectiveJunk = when (s.junk) {
                Conf.Junk.LIGHT -> listOf(3, 1, 3)
                Conf.Junk.HEAVY -> listOf(30, 10, 30)
                Conf.Junk.CUSTOM -> listOf(s.jc, s.jmin, s.jmax)
            }
            JunkPacketEditor(s.noJunk, !busy,
                onToggle = { change(s.copy(noJunk = it)) },
                onRandomize = { change(presets.randomJunk(s)) },
                onReset = {
                    change(if (defaultJunk == Conf.Junk.CUSTOM)
                        s.copy(junk = defaultJunk, jc = 5, jmin = 40, jmax = 70)
                    else s.copy(junk = defaultJunk, jc = 128, jmin = 1279, jmax = 1280))
                },
                preset = {
                    GeneratorChoice("Preset", Conf.Junk.entries, s.junk, !busy, { change(s.copy(junk = it)) }, Icons.Filled.Description) {
                        when (it) { Conf.Junk.LIGHT -> "Jc 3 · 1–3"; Conf.Junk.HEAVY -> "Jc 30 · 10–30"; Conf.Junk.CUSTOM -> "Custom" }
                    }
                }) { label ->
                    val index = listOf("Jc", "Jmin", "Jmax").indexOf(label)
                    GeneratorNumberField(label, effectiveJunk[index], !busy && s.junk == Conf.Junk.CUSTOM) { value ->
                        change(when (index) {
                            0 -> s.copy(jc = value)
                            1 -> s.copy(jmin = value)
                            else -> s.copy(jmax = value)
                        })
                    }
                }
            if (!s.noJunk && s.format != Conf.Format.XRAY) {
                PaddingHeaderEditor(s.paddingHeaders, !busy, preserveSource = true) {
                    change(s.copy(paddingHeaders = it))
                }
            }
            if (s.format == Conf.Format.WIRESOCK) {
                WireSockMaskingEditor(s.wsDomain, s.wsIp, s.wsBrowser, !busy,
                    listOf("quic", "dns"), listOf("chrome", "firefox", "curl"),
                    { change(s.copy(wsDomain = it)) }, { change(s.copy(wsIp = it)) },
                    { change(s.copy(wsBrowser = it)) }) {
                        TextButton(onClick = { change(presets.randomWireSock(s)) }, enabled = !busy) { Text("Random domain") }
                    }
            } else {
                SignatureEditor(s.i, s.format == Conf.Format.XRAY, !busy,
                    "Empty fields preserve the source; if I1 is absent, the bundled packet is used.",
                    { change(s.copy(i = it)) }) {
                        TextButton(onClick = { change(presets.randomI1(s)) }, enabled = !busy) { Text("Randomize") }
                        TextButton(onClick = { domainDialog = true }, enabled = !busy) { Text("From domain") }
                    }
            }
            if (s.format != Conf.Format.XRAY) {
                AwgAdvancedEditor(s.awg3, s.ranges, !busy,
                    { change(s.copy(awg3 = it)) }, { change(s.copy(ranges = it)) },
                    onRandomize = { change(presets.randomAwg3(s)) },
                    note = if (s.format == Conf.Format.WIRESOCK) "AWG 3.x options require a compatible WireSock version." else null) {
                        GeneratorToggle("AWG 3.1 — Disable cookies", s.awg31, !busy) { change(s.copy(awg31 = it)) }
                    }
            }
            NetworkEditor(s.mtu, s.keepalive, !busy, preserveSource = true,
                onMtu = { change(s.copy(mtu = it)) },
                onKeepalive = { change(s.copy(keepalive = it)) })
            if (s.format == Conf.Format.AWG || s.format == Conf.Format.WIRESOCK) {
                GeneratorCard("Split tunneling") {
                    GeneratorToggle("Exclude LAN", s.excludeLan, !busy) { change(presets.excludeLan(s, it)) }
                }
            }
        }
        }
        }
        if (!externalEditActions) {
            if (busy) {
                OutlinedButton(onClick = state::cancelWork, enabled = !state.resetRequested,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text(awgText("Cancel", "Отмена")) }
            } else {
                Button(enabled = state.canConvert, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                    onClick = { state.convert(scope) }) {
                    Icon(Icons.Filled.PlayArrow, null); Spacer(Modifier.width(8.dp)); Text(if (state.canRestoreResult) awgText("Apply Configuration", "Применить настройки") else awgText("Convert Configuration", "Преобразовать конфигурацию"))
                }
            }
        }
        Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
            Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Info, null)
                Text("Select or paste Proton WireGuard files and choose the output format.", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            }
        }
        if (!externalEditActions) {
            if (busy) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(if (state.importing) awgText("Importing configurations…", "Импорт конфигураций…") else awgText("Working…", "Выполняется…"))
            }
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            batch?.errors?.forEach { Text(it, color = MaterialTheme.colorScheme.error) }
            OutlinedButton(enabled = state.canReset, modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                onClick = reset) { Icon(Icons.Filled.Refresh, null); Spacer(Modifier.width(8.dp)); Text(awgText("Reset Configuration", "Сбросить конфигурацию")) }
        }
    }
    }
    if (paste) ProtonTextDialog(awgText("Paste configuration", "Вставить конфигурацию"), awgText("WireGuard configuration", "Конфигурация WireGuard"), true, { paste = false }) { value ->
        try {
            state.updateSources(ProtonImport.append(sources, ProtonParser.Source("pasted_${sources.size + 1}.conf", value)))
        } catch (e: IllegalArgumentException) {
            state.fail(state.revision, e.message ?: "Import failed")
        }
        paste = false
    }
    if (domainDialog) ProtonTextDialog("Generate QUIC I1", "Domain", false, { domainDialog = false }) { value ->
        domainDialog = false
        state.generateDomain(scope, presets, value)
    }
    if (state.resetRequested) {
        AlertDialog(onDismissRequest = state::dismissReset,
            title = { Text(awgText("Reset configuration?", "Сбросить конфигурацию?")) },
            text = { Text(awgText("Imported configurations and conversion results will be cleared. Editor settings and saved files will be kept.", "Импортированные конфигурации и результаты будут удалены. Настройки редактора и файлы сохранятся.")) },
            confirmButton = {
                TextButton(onClick = state::confirmReset,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                    Text(awgText("Reset Configuration", "Сбросить конфигурацию"))
                }
            },
            dismissButton = { TextButton(onClick = state::dismissReset) { Text(awgText("Cancel", "Отмена")) } })
    }
}

@Composable
private fun ProtonResults(
    batch: ProtonStructuredExporter.Batch,
    format: Conf.Format,
    native: Boolean,
    overMasque: Boolean,
    probeResult: ProtonMasqueChain.ProbeResult?,
    selectedAwg: ProtonAwgSelection.Candidate?,
    standaloneVerification: String?,
    onCopy: (String) -> Unit,
    onSave: (List<Conf.Output>) -> Unit,
    onImport: (String) -> Unit,
    editConfiguration: () -> Unit,
    reset: () -> Unit,
    openDiagnostics: () -> Unit,
    hasDiagnostics: Boolean
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "header") { GeneratorHeader("ProtonVPN Converter", awgText("Convert Proton WireGuard configurations", "Преобразование конфигураций Proton WireGuard"), Icons.Filled.Security) }
        items(batch.errors.size, key = { "error-$it" }) { index ->
            Text(batch.errors[index], color = MaterialTheme.colorScheme.error)
        }
        item(key = "summary") {
            Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.tertiaryContainer) {
                Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.CheckCircle, null, Modifier.size(30.dp))
                    Column(Modifier.weight(1f)) {
                        Text(awgText("Configuration generated", "Конфигурация создана"), style = MaterialTheme.typography.titleMedium)
                        if (!native && format == Conf.Format.NF_AWG) {
                            Text(standaloneVerification?.let { awgText("Verified Proton", "Proton проверен") + " · " + it }
                                ?: awgText("Manual export, connectivity unverified", "Ручной экспорт без проверки связи"))
                        } else Text(if (overMasque && probeResult != null) awgText("Both connectivity checks passed", "Обе проверки подключения пройдены") else if (overMasque) "Chain prepared — connectivity not verified" else if (batch.errors.isEmpty()) "Ready to use" else "Some files failed")
                        if (probeResult != null) Text("WARP: ${probeResult.outerMs} ms · Proton: ${probeResult.endToEndMs} ms")
                        if (selectedAwg != null) Text(awgText("Verified WARP", "WARP проверен") + " · ${selectedAwg.endpoint} · ${selectedAwg.strategyLabel}")
                    }
                }
            }
        }
        if (hasDiagnostics) item(key = "diagnostics") {
            OutlinedButton(onClick = openDiagnostics, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.AutoMirrored.Filled.List, null); Spacer(Modifier.width(8.dp)); Text(awgText("View logs", "Открыть журнал"))
            }
        }
        item(key = "actions") {
            GeneratorCard(awgText("Generated configurations (${batch.outputs.size})", "Готовые конфигурации (${batch.outputs.size})")) {
                if (batch.outputs.size > 1) {
                    GeneratorActions {
                        TextButton(onClick = { onCopy(batch.outputs.joinToString("\n") { "### ${it.fileName}\n${it.text}" }) }) { Text(awgText("Copy all", "Копировать всё")) }
                        TextButton(onClick = { onSave(batch.outputs) }) { Text(awgText("Save all", "Сохранить всё")) }
                    }
                }
            }
        }
        items(batch.outputs, key = { "output:${it.fileName}" }) { output ->
            GeneratorCard(output.fileName) {
                if (overMasque || !native && format == Conf.Format.NF_AWG) {
                    var reveal by remember(output) { mutableStateOf(false) }
                    GeneratorToggle(awgText("Show private key", "Показать закрытый ключ"), reveal, true) { reveal = it }
                    Text(awgText("Configuration contains private keys. Copy and save include the original keys.", "Конфигурация содержит закрытые ключи. При копировании и сохранении ключи включаются в файл."), style = MaterialTheme.typography.bodySmall)
                    ConfigurationPreview(when {
                        reveal -> output.text
                        overMasque -> redactChainKeys(output.text)
                        else -> ProtonStandalone.redact(output.text)
                    })
                } else ConfigurationPreview(output.text)
                GeneratorActions {
                    FilledTonalButton(onClick = { onCopy(output.text) }) { Icon(Icons.Filled.ContentCopy, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text(awgText("Copy", "Копировать")) }
                    FilledTonalButton(onClick = { onSave(listOf(output)) }) { Icon(Icons.Filled.FileDownload, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text(awgText("Save", "Сохранить")) }
                    if (!native && format in setOf(Conf.Format.AWG, Conf.Format.WIRESOCK, Conf.Format.NF_AWG))
                        FilledTonalButton(onClick = { onImport(output.text) }) { Icon(Icons.AutoMirrored.Filled.Input, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text(awgText("Share", "Поделиться")) }
                }
            }
        }
        item(key = "edit") {
            OutlinedButton(onClick = editConfiguration, modifier = Modifier.fillMaxWidth()) {
                Text(awgText("Edit configuration", "Изменить конфигурацию"))
            }
        }
        item(key = "reset") {
            OutlinedButton(onClick = reset, modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                Icon(Icons.Filled.Refresh, null); Spacer(Modifier.width(8.dp)); Text(awgText("Reset Configuration", "Сбросить конфигурацию"))
            }
        }
    }
}

@Composable private fun ProtonTextDialog(title: String, label: String, multiline: Boolean, dismiss: () -> Unit, submit: (String) -> Unit) {
    var value by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = dismiss, title = { Text(title) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            OutlinedTextField(value, { value = it }, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = !multiline, minLines = 1, maxLines = if (multiline) 6 else 1)
        }
    }, confirmButton = { TextButton(onClick = { submit(value.trim()) }, enabled = value.isNotBlank()) { Text(awgText("Confirm", "Подтвердить")) } },
        dismissButton = { TextButton(onClick = dismiss) { Text(awgText("Cancel", "Отмена")) } })
}

private fun redactChainKeys(text: String): String = try {
    fun redact(node: Any?) {
        when (node) {
            is org.json.JSONObject -> node.keys().asSequence().toList().forEach { key ->
                if (key in setOf("private_key", "pre_shared_key")) node.put(key, "<hidden>") else redact(node.opt(key))
            }
            is org.json.JSONArray -> for (i in 0 until node.length()) redact(node.opt(i))
        }
    }
    org.json.JSONObject(text).also(::redact).toString(2)
} catch (_: Exception) { "<hidden>" }
