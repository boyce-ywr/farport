package com.ywr.farport.ui.shell

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ywr.farport.R
import com.ywr.farport.core.base.tx
import com.ywr.farport.feature.files.Selectable
import com.ywr.farport.core.mux.MuxAvailability
import com.ywr.farport.core.mux.MuxDecisions
import com.ywr.farport.core.mux.MuxKind
import com.ywr.farport.core.mux.MuxMemo
import com.ywr.farport.core.mux.MuxOpenFlow
import com.ywr.farport.core.mux.MuxOpenProbe
import com.ywr.farport.core.mux.MuxOpenStep
import com.ywr.farport.core.mux.MuxResume
import com.ywr.farport.core.mux.MuxSession
import com.ywr.farport.core.mux.OpenMode
import com.ywr.farport.ui.theme.MonoFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

// ── 点主机（打开方式 = tmux / herdr）/ 继续上次：读会话 → 决定 → 接入 ──

/** 流程要做的事。 */
sealed interface MuxFlow {
    /** 点主机（或长按选了「用 tmux / herdr 打开」），要用 [kind] 打开。 */
    data class Open(val kind: MuxKind) : MuxFlow

    /** 点「继续 <名>」。 */
    data class Resume(val memo: MuxMemo) : MuxFlow
}

private sealed interface FlowUi {
    data object Loading : FlowUi
    data class Failed(val message: String) : FlowUi
    data class Missing(val kind: MuxKind) : FlowUi

    /** 多个会话：底部选择器。 */
    data class Choose(val sessions: List<MuxSession>, val suggested: String, val taken: Set<String>) : FlowUi

    /** 新建：[empty] = 一个会话也没有（问「还没有 X 会话，新建一个？」），否则是从选择器里点的「新建会话」。 */
    data class Create(val suggested: String, val empty: Boolean, val taken: Set<String>) : FlowUi
    data class Gone(val memo: MuxMemo) : FlowUi
}

/** 点主机的结果用不了时给人看的一句话（随后回退普通 shell）。 */
fun fallbackText(kind: MuxKind, host: String, step: MuxOpenStep.Fallback): String = when (step.why) {
    MuxOpenStep.Fallback.Why.NotInstalled -> tx(R.string.open_fallback_missing, kind.title)
    MuxOpenStep.Fallback.Why.Outdated -> tx(R.string.open_fallback_outdated, kind.title, step.detail.orEmpty(), kind.minimum.toString())
    MuxOpenStep.Fallback.Why.Unreachable -> tx(R.string.open_fallback_unreachable, host, step.detail.orEmpty())
    MuxOpenStep.Fallback.Why.ListFailed -> tx(R.string.open_fallback_failed, kind.title, step.detail.orEmpty())
}

/** 只显示「正在读取」在这之后还没出结果时（1.5 秒的列举大多一闪而过，不让对话框闪一下）。 */
private const val LOADING_DELAY_MS = 400L

/**
 * 点主机（owner 批准的判定顺序，见 [MuxOpenFlow]）：上次的会话还在 / 只有一个 → 直接接入；多个 → 底部选择器（含「新建会话」）；
 * 0 个 → 「还没有 X 会话，新建一个？」；没装 / 连不上 / 列举失败 → 提示一句并回退普通 shell。
 * 「继续 <名>」：会话还在一步接回去；不在了给「新建同名」「打开会话页」。任何时候都能改成普通 shell。
 */
@Composable
fun MuxFlowDialog(
    flow: MuxFlow,
    mux: MuxHost,
    last: MuxMemo?,
    onSessions: () -> Unit,
    onDismiss: () -> Unit,
) {
    var ui by remember { mutableStateOf<FlowUi>(FlowUi.Loading) }
    var showLoading by remember { mutableStateOf(false) }
    val kind = when (flow) {
        is MuxFlow.Open -> flow.kind
        is MuxFlow.Resume -> flow.memo.kind
    }
    val hostName = mux.host.displayName
    val attach = { name: String, create: Boolean ->
        onDismiss()
        mux.attach(kind, name, create, false)
    }
    val plain = {
        onDismiss()
        mux.plainShell()
    }

    LaunchedEffect(flow) {
        when (flow) {
            is MuxFlow.Open -> {
                val probe = withContext(Dispatchers.IO) { mux.probeOpen(kind) }
                val taken = (probe as? MuxOpenProbe.Listed)?.listing?.let { l -> (l.sessions.map { it.name } + l.unsupported).toSet() }.orEmpty()
                when (val step = MuxOpenFlow.decide(kind, probe, last, hostName)) {
                    is MuxOpenStep.Attach -> attach(step.session.name, false)
                    is MuxOpenStep.Fallback -> {
                        mux.notify(fallbackText(kind, hostName, step))
                        plain()
                    }
                    is MuxOpenStep.Choose -> ui = FlowUi.Choose(step.sessions, step.suggested, taken)
                    is MuxOpenStep.AskCreate -> ui = FlowUi.Create(step.suggested, empty = true, taken = taken)
                }
            }
            is MuxFlow.Resume -> {
                val probe = withContext(Dispatchers.IO) { runCatching { mux.service(kind).probe() } }.getOrElse {
                    ui = FlowUi.Failed(it.message?.takeIf(String::isNotBlank) ?: it.javaClass.simpleName)
                    return@LaunchedEffect
                }
                val listing = probe.listing
                ui = when {
                    probe.availability == MuxAvailability.Missing -> FlowUi.Missing(kind)
                    listing == null -> FlowUi.Failed(tx(R.string.mux_outdated_note, kind.title, (probe.availability as? MuxAvailability.Outdated)?.version.orEmpty(), kind.minimum.toString()))
                    else -> when (val r = MuxDecisions.resume(flow.memo, listing)) {
                        is MuxResume.Continue -> {
                            attach(r.session.name, false)
                            return@LaunchedEffect
                        }
                        is MuxResume.Gone -> FlowUi.Gone(r.memo)
                        MuxResume.Nothing -> FlowUi.Gone(flow.memo)
                    }
                }
            }
        }
    }
    LaunchedEffect(Unit) {
        delay(LOADING_DELAY_MS)
        showLoading = true
    }

    when (val s = ui) {
        FlowUi.Loading -> if (showLoading && !mux.promptPending()) {
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text(tx(R.string.mux_flow_title, kind.title, hostName)) },
                text = { Text(tx(R.string.mux_loading, kind.title)) },
                confirmButton = { TextButton(plain) { Text(tx(R.string.mux_plain_shell)) } },
                dismissButton = { TextButton(onDismiss) { Text(tx(R.string.cancel)) } },
            )
        }
        is FlowUi.Choose -> SessionChooser(
            kind, hostName, s.sessions, last?.takeIf { it.kind == kind }?.session,
            onPick = { attach(it, false) },
            onNew = { ui = FlowUi.Create(s.suggested, empty = false, taken = s.taken) },
            onPlain = plain,
            onDismiss = onDismiss,
        )
        is FlowUi.Create -> CreateDialog(kind, hostName, s, onCreate = { attach(it, true) }, onPlain = plain, onDismiss = onDismiss)
        is FlowUi.Failed, is FlowUi.Missing, is FlowUi.Gone -> AlertDialog(
            onDismissRequest = onDismiss,
            title = {
                Text(
                    when (s) {
                        is FlowUi.Gone -> tx(R.string.mux_gone_title, s.memo.session)
                        is FlowUi.Missing -> tx(R.string.mux_missing_title, kind.title)
                        else -> tx(R.string.mux_flow_title, kind.title, hostName)
                    },
                )
            },
            text = {
                // 报错原文、安装地址都可以长按选中
                Selectable {
                when (s) {
                    is FlowUi.Failed -> Text(s.message, color = MaterialTheme.colorScheme.error)
                    is FlowUi.Missing -> Column {
                        Text(tx(if (kind == MuxKind.Tmux) R.string.mux_missing_tmux else R.string.mux_missing_herdr))
                        if (kind == MuxKind.Herdr) Text(HERDR_URL, style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily), color = MaterialTheme.colorScheme.primary)
                    }
                    is FlowUi.Gone -> Text(tx(R.string.mux_gone_detail, s.memo.kind.title, s.memo.session))
                }
                }
            },
            confirmButton = {
                if (s is FlowUi.Gone) TextButton({ attach(s.memo.session, true) }) { Text(tx(R.string.mux_recreate)) }
                else TextButton(plain) { Text(tx(R.string.mux_plain_shell)) }
            },
            dismissButton = {
                Row {
                    if (s is FlowUi.Gone) {
                        TextButton({
                            onDismiss()
                            onSessions()
                        }) { Text(tx(R.string.mux_open_sessions)) }
                    }
                    TextButton(onDismiss) { Text(tx(R.string.cancel)) }
                }
            },
        )
    }
}

/** 多个会话时的底部选择器：会话（上次用的在最前）→「新建会话…」→「普通 shell」。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SessionChooser(
    kind: MuxKind,
    hostName: String,
    sessions: List<MuxSession>,
    last: String?,
    onPick: (String) -> Unit,
    onNew: () -> Unit,
    onPlain: () -> Unit,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = state,
        sheetMaxWidth = 640.dp,
        containerColor = scheme.surface,
        shape = RoundedCornerShape(topStart = Ui.RadiusLarge, topEnd = Ui.RadiusLarge),
        dragHandle = { BottomSheetDefaults.DragHandle(Modifier.clearAndSetSemantics { }) },
    ) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 8.dp)) {
            Text(
                tx(R.string.mux_flow_title, kind.title, hostName),
                modifier = Modifier.padding(start = 20.dp, end = 20.dp).semantics { heading() },
                style = MaterialTheme.typography.bodyLarge,
                color = scheme.onSurface,
            )
            Text(
                tx(R.string.mux_choose, sessions.size, kind.title),
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 2.dp, bottom = 6.dp),
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
            LazyColumn(Modifier.weight(1f, fill = false)) {
                items(sessions.distinctBy { it.name }, key = { it.name }) { s ->
                    val meta = buildList {
                        if (s.kind == MuxKind.Tmux) add(tx(R.string.mux_windows, s.windows))
                        if (s.attached > 0) add(tx(R.string.mux_attached, s.attached))
                        if (s.name == last) add(tx(R.string.mux_badge_last))
                    }.joinToString(" · ")
                    SheetRow(s.name, meta, mono = true, clickLabel = tx(R.string.mux_attach)) { onPick(s.name) }
                }
                item(key = "new") { SheetRow("+ " + tx(R.string.mux_new_session), null, accent = true, clickLabel = tx(R.string.mux_new_session), onClick = onNew) }
                item(key = "plain") { SheetRow(tx(R.string.mux_plain_shell), null, clickLabel = tx(R.string.mux_plain_shell), onClick = onPlain) }
            }
        }
    }
}

@Composable
private fun SheetRow(title: String, meta: String?, mono: Boolean = false, accent: Boolean = false, clickLabel: String, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable(onClickLabel = clickLabel, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            Modifier.weight(1f),
            style = if (mono) MaterialTheme.typography.bodyMedium.copy(fontFamily = MonoFamily) else MaterialTheme.typography.bodyMedium,
            color = if (accent) scheme.primary else scheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (!meta.isNullOrEmpty()) {
            Text(meta, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, maxLines = 1)
        }
    }
}

/** 新建会话：默认名 `<主机名>-1`（可改，校验与 macOS 一致、不能与现有会话重名）。tmux = `new -As`，herdr = 在终端里跑 herdr。 */
@Composable
private fun CreateDialog(kind: MuxKind, hostName: String, s: FlowUi.Create, onCreate: (String) -> Unit, onPlain: () -> Unit, onDismiss: () -> Unit) {
    var name by remember(s) { mutableStateOf(s.suggested) }
    val problem = kind.nameProblem(name) ?: if (name in s.taken) tx(R.string.mux_name_in_use, name) else null
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (s.empty) tx(R.string.open_empty_title, kind.title) else tx(R.string.open_new_title, kind.title, hostName)) },
        text = {
            Column {
                Text(
                    tx(if (kind.createsInBackground) R.string.mux_create_detail_bg else R.string.mux_create_detail_terminal, kind.title),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.trim() },
                    label = { Text(tx(R.string.mux_session_name)) },
                    singleLine = true,
                    isError = problem != null,
                    supportingText = problem?.let { p -> { Text(p) } },
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = MonoFamily),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii),
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
            }
        },
        confirmButton = { TextButton({ onCreate(name) }, enabled = problem == null) { Text(tx(R.string.mux_create_and_attach)) } },
        dismissButton = {
            Row {
                TextButton(onPlain) { Text(tx(R.string.mux_plain_shell)) }
                TextButton(onDismiss) { Text(tx(R.string.cancel)) }
            }
        },
    )
}

/**
 * 打开方式的名字（工具名 tmux / herdr 不翻译）。「跟随全局」默认带上当前全局值（「跟随全局 = 当前 普通 shell」），
 * [short] 时只写「跟随全局」（放不下的小选择条）。
 */
fun openModeLabel(mode: OpenMode, global: OpenMode, short: Boolean = false): String = when (mode) {
    OpenMode.FollowGlobal -> if (short) tx(R.string.open_mode_follow) else tx(R.string.open_mode_follow_current, openModeLabel(mode.resolve(global), global))
    OpenMode.Shell -> tx(R.string.open_mode_shell)
    OpenMode.Tmux, OpenMode.Herdr -> mode.id
}
