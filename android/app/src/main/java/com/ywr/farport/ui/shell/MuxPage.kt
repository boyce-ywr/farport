package com.ywr.farport.ui.shell

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.ywr.farport.R
import com.ywr.farport.core.base.WpLog
import com.ywr.farport.core.base.tx
import com.ywr.farport.core.mux.MuxAvailability
import com.ywr.farport.core.mux.MuxDecisions
import com.ywr.farport.core.mux.MuxEntryPlan
import com.ywr.farport.core.mux.MuxKind
import com.ywr.farport.core.mux.MuxMemo
import com.ywr.farport.core.mux.MuxNames
import com.ywr.farport.core.mux.MuxProbe
import com.ywr.farport.core.mux.MuxResume
import com.ywr.farport.core.mux.MuxService
import com.ywr.farport.core.mux.MuxSession
import com.ywr.farport.data.HostProfile
import com.ywr.farport.ui.ChoiceRow
import com.ywr.farport.ui.StatusDot
import com.ywr.farport.ui.TextAction
import com.ywr.farport.ui.TopBar
import com.ywr.farport.ui.theme.MonoFamily
import com.ywr.farport.ui.theme.WpTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 会话页 / 接入流程要的宿主能力（由 Activity 组装；会话层命令都走这台主机的共享 SSH 连接）。 */
class MuxHost(
    val host: HostProfile,
    val service: (MuxKind) -> MuxService,
    /** 接入（[create] = herdr 在终端里新建；[detachOthers] = tmux `-d`）。会顺带记成「上次的会话」。 */
    val attach: (kind: MuxKind, name: String, create: Boolean, detachOthers: Boolean) -> Unit,
    val plainShell: () -> Unit,
    val renamed: (MuxKind, String, String) -> Unit,
    val ended: (MuxKind, String) -> Unit,
)

/** 远端命令（阻塞）放到 IO 线程；[MuxException] 与连接失败都变成一句给人看的话。 */
private suspend fun <T> muxCall(block: () -> T): Result<T> = withContext(Dispatchers.IO) {
    runCatching(block).onFailure { e -> WpLog.event("mux", "call.failed", "error" to e.javaClass.simpleName) }
}

private fun Throwable.text(): String = message?.takeIf { it.isNotBlank() } ?: javaClass.simpleName

/** 页面上一种工具的状态。 */
@Stable
private class MuxSectionState {
    var probe by mutableStateOf<MuxProbe?>(null)
    var error by mutableStateOf<String?>(null)
    val loaded: Boolean get() = probe != null || error != null
    val sessions: List<MuxSession> get() = probe?.listing?.sessions.orEmpty()
    val available: Boolean get() = probe?.availability is MuxAvailability.Available
}

/** 等待确认 / 输入的一步。 */
private sealed interface MuxAsk {
    data class Create(val kinds: List<MuxKind>, val suggested: String) : MuxAsk
    data class Rename(val session: MuxSession) : MuxAsk
    data class Kill(val session: MuxSession) : MuxAsk
    data class Stop(val session: MuxSession) : MuxAsk
}

private val PAGE_KINDS = listOf(MuxKind.Tmux, MuxKind.Herdr)

/**
 * 「远端会话」页：这台主机上的 tmux / herdr 会话。点一个 = 接入；顶部「新建会话」「普通 shell」；
 * 没装 tmux / herdr 时给安装提示、普通 shell 照常可用。会话与终端连接各自独立：关掉终端标签只是断开，「结束会话」才终止任务。
 */
@Composable
fun MuxSessionsScreen(
    mux: MuxHost,
    last: MuxMemo?,
    entry: MuxKind?,
    onEntry: (MuxKind?) -> Unit,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val sections = remember(mux.host.id) { PAGE_KINDS.associateWith { MuxSectionState() } }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var ask by remember { mutableStateOf<MuxAsk?>(null) }
    var refreshing by remember { mutableStateOf(false) }

    suspend fun refresh() {
        refreshing = true
        PAGE_KINDS.map { kind ->
            scope.async {
                val st = sections.getValue(kind)
                muxCall { mux.service(kind).probe() }
                    .onSuccess { st.probe = it; st.error = null }
                    .onFailure { st.error = it.text() }
            }
        }.forEach { it.await() }
        refreshing = false
    }

    /** 跑一个会改变会话的操作，完了刷新列表。 */
    fun perform(op: () -> Unit, after: () -> Unit = {}) {
        if (busy) return
        busy = true
        message = null
        scope.launch {
            muxCall(op).onSuccess { after() }.onFailure { message = it.text() }
            busy = false
            refresh()
        }
    }

    LaunchedEffect(mux.host.id) {
        // 每 10 秒刷新一次（看得到别处新建 / 结束的会话、附着数的变化）；离开页面即停
        while (isActive) {
            refresh()
            delay(10_000)
        }
    }

    val tmux = sections.getValue(MuxKind.Tmux)
    val herdr = sections.getValue(MuxKind.Herdr)
    val usable = PAGE_KINDS.filter { sections.getValue(it).available }
    val allNames = PAGE_KINDS.flatMap { sections.getValue(it).sessions.map(MuxSession::name) }

    LazyColumn(Modifier.fillMaxSize().padding(horizontal = Ui.PagePadding)) {
        item(key = "top") {
            TopBar(tx(R.string.mux_page_title), onBack) {
                TextAction(tx(R.string.mux_refresh), enabled = !refreshing) { scope.launch { refresh() } }
            }
        }
        item(key = "host") {
            Text(
                mux.host.name.ifBlank { mux.host.host } + " · " + mux.host.address,
                modifier = Modifier.padding(start = 4.dp, bottom = 4.dp),
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        item(key = "actions") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextAction(tx(R.string.mux_new_session), emphasized = true, enabled = usable.isNotEmpty() && !busy) {
                    ask = MuxAsk.Create(usable, MuxNames.suggest(allNames))
                }
                TextAction(tx(R.string.mux_plain_shell), onClick = mux.plainShell)
                if (busy || refreshing) {
                    Text(tx(R.string.mux_working), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        message?.let { m ->
            item(key = "message") {
                Text(m, Modifier.fillMaxWidth().padding(4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        }
        if (last != null) {
            item(key = "last") { LastSessionRow(last, sections.getValue(last.kind), mux, busy) { perform(it) } }
        }

        section(
            MuxKind.Tmux, tmux, last, busy, mux,
            onCreate = { ask = MuxAsk.Create(listOf(MuxKind.Tmux), MuxNames.suggest(allNames)) },
            onAsk = { ask = it },
        )
        section(
            MuxKind.Herdr, herdr, last, busy, mux,
            onCreate = { ask = MuxAsk.Create(listOf(MuxKind.Herdr), MuxNames.suggest(allNames)) },
            onAsk = { ask = it },
        )

        item(key = "entry-title") { GroupTitle(tx(R.string.mux_entry_title)) }
        item(key = "entry") {
            Column {
                ChoiceRow(
                    listOf<Pair<MuxKind?, String>>(null to tx(R.string.mux_entry_plain)) +
                        PAGE_KINDS.filter { sections.getValue(it).available || it == entry }.map { it to it.title },
                    entry,
                ) { onEntry(it) }
                Text(
                    tx(R.string.mux_entry_detail),
                    Modifier.padding(start = 4.dp, top = 2.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        item(key = "footer") {
            Text(
                tx(R.string.mux_footer),
                Modifier.padding(start = 4.dp, top = 14.dp, bottom = 16.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    when (val a = ask) {
        null -> {}
        is MuxAsk.Create -> NameDialog(
            title = tx(R.string.mux_new_session),
            kinds = a.kinds,
            initial = a.suggested,
            confirm = tx(R.string.mux_create_and_attach),
            detail = { k -> tx(if (k.createsInBackground) R.string.mux_create_detail_bg else R.string.mux_create_detail_terminal, k.title) },
            taken = { k, n -> sections.getValue(k).sessions.any { it.name == n } },
            onDismiss = { ask = null },
        ) { kind, name ->
            ask = null
            if (kind.createsInBackground) perform({ mux.service(kind).create(name) }) { mux.attach(kind, name, false, false) }
            else mux.attach(kind, name, true, false)
        }
        is MuxAsk.Rename -> NameDialog(
            title = tx(R.string.mux_rename_title, a.session.name),
            kinds = listOf(a.session.kind),
            initial = a.session.name,
            confirm = tx(R.string.mux_rename),
            detail = { k -> if (k == MuxKind.Herdr) tx(R.string.mux_rename_herdr_detail) else null },
            taken = { k, n -> n != a.session.name && sections.getValue(k).sessions.any { it.name == n } },
            onDismiss = { ask = null },
        ) { kind, name ->
            ask = null
            perform({ mux.service(kind).rename(a.session.name, name) }) { mux.renamed(kind, a.session.name, name) }
        }
        is MuxAsk.Kill -> ConfirmDialog(
            title = tx(if (a.session.running) R.string.mux_kill_title else R.string.mux_delete_title, a.session.name),
            detail = tx(if (a.session.running) R.string.mux_kill_detail else R.string.mux_delete_detail, a.session.kind.title),
            confirm = tx(if (a.session.running) R.string.mux_kill else R.string.mux_delete),
            onConfirm = { perform({ mux.service(a.session.kind).kill(a.session) }) { mux.ended(a.session.kind, a.session.name) } },
            onDismiss = { ask = null },
        )
        is MuxAsk.Stop -> ConfirmDialog(
            title = tx(R.string.mux_stop_title, a.session.name),
            detail = tx(R.string.mux_stop_detail),
            confirm = tx(R.string.mux_stop),
            onConfirm = { perform({ mux.service(MuxKind.Herdr).stop(a.session.name) }) },
            onDismiss = { ask = null },
        )
    }
}

/** 「上次」那一行：会话还在 = 一步继续；不在了 = 新建同名。 */
@Composable
private fun LastSessionRow(last: MuxMemo, st: MuxSectionState, mux: MuxHost, busy: Boolean, perform: (() -> Unit) -> Unit) {
    if (!st.loaded) return
    val resume = MuxDecisions.resume(last, st.probe?.listing)
    val ago = relativeTime(last.at)
    when (resume) {
        is MuxResume.Continue -> HostRow(
            title = tx(R.string.mux_continue, last.session),
            meta = tx(R.string.mux_last_used, last.kind.title, ago),
            onClick = { mux.attach(last.kind, last.session, false, false) },
            clickLabel = tx(R.string.mux_attach),
            status = WpTheme.extras.chrome.ok,
        )
        is MuxResume.Gone -> HostRow(
            title = tx(R.string.mux_last_gone_title, last.session),
            meta = tx(R.string.mux_last_gone_meta, last.kind.title, ago),
            onClick = {},
            clickLabel = tx(R.string.mux_recreate),
            status = WpTheme.extras.chrome.error,
            action = if (st.available && !busy) RowAction(tx(R.string.mux_recreate)) {
                if (last.kind.createsInBackground) perform { mux.service(last.kind).create(last.session); mux.attach(last.kind, last.session, false, false) }
                else mux.attach(last.kind, last.session, true, false)
            } else null,
        )
        MuxResume.Nothing -> {}
    }
}

private fun LazyListScope.section(
    kind: MuxKind,
    st: MuxSectionState,
    last: MuxMemo?,
    busy: Boolean,
    mux: MuxHost,
    onCreate: () -> Unit,
    onAsk: (MuxAsk) -> Unit,
) {
    // 分组标题带版本号（「tmux · 3.6」）；认不出版本的（自编译的 tmux master）带原文
    val version = (st.probe?.availability as? MuxAvailability.Available)?.version?.let { v -> MuxKind.parseVersion(v)?.toString() ?: v }
    item(key = "t:" + kind.id) { GroupTitle(kind.title + (version?.let { " · $it" } ?: "")) }
    val probe = st.probe
    when {
        !st.loaded -> item(key = "loading:" + kind.id) { Note(tx(R.string.mux_loading, kind.title)) }
        st.error != null && probe == null -> item(key = "error:" + kind.id) { Note(tx(R.string.mux_read_failed, st.error.orEmpty()), error = true) }
        probe?.availability == MuxAvailability.Missing -> item(key = "missing:" + kind.id) { MissingTool(kind, mux.plainShell) }
        probe?.availability is MuxAvailability.Outdated -> item(key = "old:" + kind.id) {
            Note(tx(R.string.mux_outdated_note, kind.title, (probe.availability as MuxAvailability.Outdated).version, kind.minimum.toString()), error = true)
        }
        st.sessions.isEmpty() -> item(key = "empty:" + kind.id) {
            InlineEmpty(tx(R.string.mux_empty, kind.title), tx(R.string.mux_new_session)) { if (!busy) onCreate() }
        }
        else -> {
            val ordered = MuxDecisions.ordered(st.sessions, last?.takeIf { it.kind == kind }?.session)
            items(ordered, key = { kind.id + ":" + it.name }) { s -> SessionRow(s, last, busy, mux, onAsk) }
        }
    }
    probe?.listing?.unsupported?.takeIf { it.isNotEmpty() }?.let { names ->
        item(key = "unsupported:" + kind.id) { Note(tx(R.string.mux_unsupported_names, names.size, kind.title)) }
    }
}

@Composable
private fun SessionRow(s: MuxSession, last: MuxMemo?, busy: Boolean, mux: MuxHost, onAsk: (MuxAsk) -> Unit) {
    val chrome = WpTheme.extras.chrome
    val isLast = last != null && last.kind == s.kind && last.session == s.name
    val meta = buildList {
        when (s.kind) {
            MuxKind.Tmux -> {
                add(tx(R.string.mux_windows, s.windows))
                if (s.attached > 0) add(tx(R.string.mux_attached, s.attached))
                if (s.lastActiveAt > 0) add(tx(R.string.mux_active, relativeTime(s.lastActiveAt * 1000)))
            }
            MuxKind.Herdr -> add(tx(if (s.running) R.string.mux_running else R.string.mux_stopped))
        }
    }.joinToString(" · ")
    val menu = buildList {
        add(RowAction(tx(if (s.running) R.string.mux_attach else R.string.mux_resume)) { mux.attach(s.kind, s.name, false, false) })
        if (s.kind == MuxKind.Tmux && s.attached > 0) add(RowAction(tx(R.string.mux_attach_detach, s.attached)) { mux.attach(s.kind, s.name, false, true) })
        if (!busy) {
            if (s.renamable) add(RowAction(tx(R.string.mux_rename_menu)) { onAsk(MuxAsk.Rename(s)) })
            if (s.kind == MuxKind.Herdr && s.running) add(RowAction(tx(R.string.mux_stop_menu)) { onAsk(MuxAsk.Stop(s)) })
            add(RowAction(tx(if (s.running) R.string.mux_kill_menu else R.string.mux_delete_menu), danger = true) { onAsk(MuxAsk.Kill(s)) })
        }
    }
    HostRow(
        title = s.name,
        meta = meta,
        onClick = { mux.attach(s.kind, s.name, false, false) },
        clickLabel = tx(if (s.running) R.string.mux_attach else R.string.mux_resume),
        status = when {
            !s.running -> chrome.busy
            s.attached > 0 -> chrome.ok
            else -> null
        },
        badge = if (isLast) tx(R.string.mux_badge_last) else null,
        menu = menu,
    )
}

@Composable
private fun Note(text: String, error: Boolean = false) {
    Text(
        text,
        Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp),
        style = MaterialTheme.typography.bodySmall,
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** 没装这个工具：说清楚、给安装办法，普通 shell 照常可用（不报错、不弹框）。 */
@Composable
private fun MissingTool(kind: MuxKind, plainShell: () -> Unit) {
    val uri = LocalUriHandler.current
    Column {
        InlineEmpty(
            tx(if (kind == MuxKind.Tmux) R.string.mux_missing_tmux else R.string.mux_missing_herdr),
            tx(R.string.mux_plain_shell),
            plainShell,
        )
        if (kind == MuxKind.Herdr) {
            TextAction(HERDR_URL, emphasized = true, description = tx(R.string.mux_open_herdr_site)) { runCatching { uri.openUri(HERDR_URL) } }
        }
    }
}

const val HERDR_URL = "https://herdr.dev"

/** 输会话名：默认名、即时校验（与 macOS 同一套规则）、重名提示。[kinds] 多于一个时可选工具。 */
@Composable
private fun NameDialog(
    title: String,
    kinds: List<MuxKind>,
    initial: String,
    confirm: String,
    detail: (MuxKind) -> String?,
    taken: (MuxKind, String) -> Boolean,
    onDismiss: () -> Unit,
    onConfirm: (MuxKind, String) -> Unit,
) {
    var kind by remember { mutableStateOf(kinds.first()) }
    var name by remember { mutableStateOf(initial) }
    val problem = kind.nameProblem(name) ?: if (taken(kind, name)) tx(R.string.mux_name_in_use, name) else null
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                if (kinds.size > 1) ChoiceRow(kinds.map { it to it.title }, kind) { kind = it }
                detail(kind)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.trim() },
                    label = { Text(tx(R.string.mux_session_name)) },
                    singleLine = true,
                    isError = problem != null && name.isNotEmpty(),
                    supportingText = problem?.let { p -> { Text(p) } },
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = MonoFamily),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii),
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
            }
        },
        confirmButton = { TextButton({ onConfirm(kind, name) }, enabled = problem == null) { Text(confirm) } },
        dismissButton = { TextButton(onDismiss) { Text(tx(R.string.cancel)) } },
    )
}

// ── 连接时进入 / 继续上次：一个小对话框走完「读会话 → 决定 → 接入」 ──

/** 对话框要做的事。 */
sealed interface MuxFlow {
    /** 点主机、这台主机设了「连接时进入 [kind]」。 */
    data class Entry(val kind: MuxKind) : MuxFlow

    /** 点「继续 <名>」。 */
    data class Resume(val memo: MuxMemo) : MuxFlow
}

private sealed interface FlowStep {
    data object Loading : FlowStep
    data class Failed(val message: String) : FlowStep
    data class Missing(val kind: MuxKind) : FlowStep
    data class Plan(val kind: MuxKind, val plan: MuxEntryPlan) : FlowStep
    data class Gone(val memo: MuxMemo, val others: List<MuxSession>) : FlowStep
}

/**
 * 接入流程（照 macOS「连接时进入」）：没有会话先问要不要新建；只有一个直接进；多个让用户选。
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
    val scope = rememberCoroutineScope()
    var step by remember { mutableStateOf<FlowStep>(FlowStep.Loading) }
    val kind = when (flow) {
        is MuxFlow.Entry -> flow.kind
        is MuxFlow.Resume -> flow.memo.kind
    }
    LaunchedEffect(flow) {
        val probe = muxCall { mux.service(kind).probe() }.getOrElse {
            step = FlowStep.Failed(it.text())
            return@LaunchedEffect
        }
        val listing = probe.listing
        step = when {
            probe.availability == MuxAvailability.Missing -> FlowStep.Missing(kind)
            listing == null -> FlowStep.Failed(tx(R.string.mux_outdated_note, kind.title, (probe.availability as? MuxAvailability.Outdated)?.version.orEmpty(), kind.minimum.toString()))
            flow is MuxFlow.Resume -> when (val r = MuxDecisions.resume(flow.memo, listing)) {
                is MuxResume.Continue -> {
                    onDismiss()
                    mux.attach(kind, r.session.name, false, false)
                    return@LaunchedEffect
                }
                is MuxResume.Gone -> FlowStep.Gone(r.memo, r.others.filter { it.running })
                MuxResume.Nothing -> FlowStep.Gone(flow.memo, emptyList())
            }
            else -> when (val plan = MuxDecisions.entry(listing.sessions, last?.takeIf { it.kind == kind }?.session)) {
                is MuxEntryPlan.Attach -> {
                    onDismiss()
                    mux.attach(kind, plan.session.name, false, false)
                    return@LaunchedEffect
                }
                else -> FlowStep.Plan(kind, plan)
            }
        }
    }

    fun create(name: String) {
        if (kind.createsInBackground) {
            step = FlowStep.Loading
            scope.launch {
                muxCall { mux.service(kind).create(name) }
                    .onSuccess {
                        onDismiss()
                        mux.attach(kind, name, false, false)
                    }
                    .onFailure { step = FlowStep.Failed(it.text()) }
            }
        } else {
            onDismiss()
            mux.attach(kind, name, true, false)
        }
    }

    val plain = {
        onDismiss()
        mux.plainShell()
    }
    var name by remember { mutableStateOf("") }
    var chosen by remember { mutableStateOf<String?>(null) }
    val s = step
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                when (s) {
                    is FlowStep.Gone -> tx(R.string.mux_gone_title, s.memo.session)
                    is FlowStep.Missing -> tx(R.string.mux_missing_title, kind.title)
                    else -> tx(R.string.mux_flow_title, kind.title, mux.host.name.ifBlank { mux.host.host })
                },
            )
        },
        text = {
            Column {
                when (s) {
                    FlowStep.Loading -> Text(tx(R.string.mux_loading, kind.title))
                    is FlowStep.Failed -> Text(s.message, color = MaterialTheme.colorScheme.error)
                    is FlowStep.Missing -> {
                        Text(tx(if (kind == MuxKind.Tmux) R.string.mux_missing_tmux else R.string.mux_missing_herdr))
                        if (kind == MuxKind.Herdr) Text(HERDR_URL, style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFamily), color = MaterialTheme.colorScheme.primary)
                    }
                    is FlowStep.Gone -> Text(tx(R.string.mux_gone_detail, s.memo.kind.title, s.memo.session))
                    is FlowStep.Plan -> when (val p = s.plan) {
                        is MuxEntryPlan.AskCreate -> {
                            if (name.isEmpty()) name = p.suggested
                            Text(tx(R.string.mux_empty_ask, kind.title))
                            val problem = kind.nameProblem(name)
                            OutlinedTextField(
                                value = name,
                                onValueChange = { name = it.trim() },
                                label = { Text(tx(R.string.mux_session_name)) },
                                singleLine = true,
                                isError = problem != null,
                                supportingText = problem?.let { pr -> { Text(pr) } },
                                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = MonoFamily),
                                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii),
                                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                            )
                        }
                        is MuxEntryPlan.Choose -> {
                            if (chosen == null) chosen = p.preselected ?: p.sessions.first().name
                            Text(tx(R.string.mux_choose, p.sessions.size, kind.title), Modifier.padding(bottom = 4.dp))
                            ChoiceList(p.sessions, chosen, last?.takeIf { it.kind == kind }?.session) { chosen = it }
                        }
                        is MuxEntryPlan.Attach -> Text(tx(R.string.mux_loading, kind.title))
                    }
                }
            }
        },
        confirmButton = {
            when (s) {
                is FlowStep.Plan -> when (val p = s.plan) {
                    is MuxEntryPlan.AskCreate -> TextButton({ create(name) }, enabled = kind.isValidName(name)) { Text(tx(R.string.mux_create_and_attach)) }
                    is MuxEntryPlan.Choose -> TextButton({
                        val pick = chosen ?: return@TextButton
                        onDismiss()
                        mux.attach(kind, pick, false, false)
                    }) { Text(tx(R.string.mux_attach)) }
                    is MuxEntryPlan.Attach -> {}
                }
                is FlowStep.Gone -> TextButton({ create(s.memo.session) }) { Text(tx(R.string.mux_recreate)) }
                else -> TextButton(plain) { Text(tx(R.string.mux_plain_shell)) }
            }
        },
        dismissButton = {
            Row {
                when (s) {
                    is FlowStep.Gone -> TextButton({
                        onDismiss()
                        onSessions()
                    }) { Text(tx(R.string.mux_open_sessions)) }
                    is FlowStep.Plan -> TextButton(plain) { Text(tx(R.string.mux_plain_shell)) }
                    else -> {}
                }
                TextButton(onDismiss) { Text(tx(R.string.cancel)) }
            }
        },
    )
}

/** 多个会话时的单选列表（名字等宽、带窗口数 / 附着数）。 */
@Composable
private fun ChoiceList(sessions: List<MuxSession>, chosen: String?, last: String?, onPick: (String) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Column {
        for (s in sessions.take(8)) {
            val on = s.name == chosen
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .selectable(selected = on, role = Role.RadioButton) { onPick(s.name) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = on, onClick = null)
                Text(
                    s.name,
                    Modifier.weight(1f).padding(start = 8.dp),
                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = MonoFamily),
                    color = if (on) scheme.primary else scheme.onSurface,
                    maxLines = 1,
                )
                val meta = buildList {
                    if (s.kind == MuxKind.Tmux) add(tx(R.string.mux_windows, s.windows))
                    if (s.attached > 0) add(tx(R.string.mux_attached, s.attached))
                    if (s.name == last) add(tx(R.string.mux_badge_last))
                }.joinToString(" · ")
                Text(meta, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
            }
        }
        if (sessions.size > 8) Text(tx(R.string.mux_more_in_page, sessions.size - 8), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
    }
}

// ── 终端断开时：看一眼会话还在不在 ──

/**
 * 接在 tmux / herdr 会话上的终端断开了：去远端看一眼会话还在不在。还在 → 「重连会回到 <名>」；
 * 不在了 → 「新建同名并接入」「打开会话页」。读不到（网络还没恢复）就只说重连时会再接入。
 */
@Composable
fun MuxDisconnectedNote(
    mux: MuxHost,
    kind: MuxKind,
    name: String,
    /** 新建同名会话之后在这个终端上重连（tmux）；herdr 由 [MuxHost.attach] 开一个新终端在里面新建。 */
    onRecreated: () -> Unit,
    onSessions: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var exists by remember { mutableStateOf<Boolean?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(kind, name) { exists = muxCall { mux.service(kind).exists(name) }.getOrNull() }
    val scheme = MaterialTheme.colorScheme
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(top = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            when (exists) {
                true -> {
                    StatusDot(WpTheme.extras.chrome.ok)
                    Spacer(Modifier.padding(start = 6.dp))
                }
                false -> {
                    StatusDot(WpTheme.extras.chrome.error)
                    Spacer(Modifier.padding(start = 6.dp))
                }
                null -> {}
            }
            Text(
                when (exists) {
                    true -> tx(R.string.mux_note_alive, kind.title, name)
                    false -> tx(R.string.mux_note_gone, kind.title, name)
                    null -> tx(R.string.mux_note_unknown, kind.title, name)
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (exists == false) scheme.error else scheme.onSurfaceVariant,
            )
        }
        failure?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.error) }
        if (exists == false) {
            Row {
                TextAction(tx(R.string.mux_recreate), emphasized = true, enabled = !busy) {
                    if (kind.createsInBackground) {
                        busy = true
                        scope.launch {
                            muxCall { mux.service(kind).create(name) }
                                .onSuccess { onRecreated() }
                                .onFailure { failure = it.text() }
                            busy = false
                        }
                    } else {
                        mux.attach(kind, name, true, false)
                    }
                }
                TextAction(tx(R.string.mux_open_sessions), onClick = onSessions)
            }
        }
    }
    Spacer(Modifier.height(2.dp))
}
