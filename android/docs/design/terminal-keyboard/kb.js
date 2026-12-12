/* Farport 终端键盘视觉稿 —— 生成器。
 * 用法：FarportKb.phone(容器, { scheme:'A'|'B'|'C', theme:'dark'|'light', scene:'base'|… , scale:2.625 })
 *       FarportKb.keyboard(容器, { scheme, theme, state })   // 只画键盘（规格板用）
 * 所有尺寸单位都是 dp（1 CSS px = 1 dp），规格数字与 README 的规格表一一对应，改这里要同步改表。 */
(function () {
  'use strict';
  const W = 1080 / 2.625;           // 411.4286 dp
  const H = 2400 / 2.625;           // 914.2857 dp
  const COLS = 52;                  // 13sp 等宽在 411dp 宽屏上的列数
  const PAD = 4, GAP = 4;           // 面板左右内边距、键间距

  // ── 图标（24 × 24 线框，描边 1.8，和应用里 ic_term_attach 同一路数）──
  const P = {
    shift: '<path d="M12 4.5 4.5 12.5H9V19h6v-6.5h4.5z"/>',
    bksp: '<path d="M9.2 5.5H19a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2H9.2L3 12z"/><path d="m12.2 9.6 4.8 4.8m0-4.8-4.8 4.8"/>',
    enter: '<path d="M19 5.5V11a3 3 0 0 1-3 3H6"/><path d="m10 9.8-4.2 4.2 4.2 4.2"/>',
    newline: '<path d="M4 6.5h16"/><path d="M4 12h11.8a3 3 0 0 1 0 6H11"/><path d="m13 15.6-2.4 2.4 2.4 2.4"/><path d="M4 17.5h3"/>',
    kbd: '<rect x="2.5" y="5.5" width="19" height="13" rx="2.2"/><path d="M6.2 9.6h.01M9.1 9.6h.01M12 9.6h.01M14.9 9.6h.01M17.8 9.6h.01M6.2 12.4h.01M9.1 12.4h.01M12 12.4h.01M14.9 12.4h.01M17.8 12.4h.01M8.2 15.3h7.6"/>',
    paste: '<path d="M9 5H7a2 2 0 0 0-2 2v11.5a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2V7a2 2 0 0 0-2-2h-2"/><rect x="9" y="3.2" width="6" height="3.6" rx="1.2"/><path d="M9 12h6M9 15.5h4"/>',
    copy: '<rect x="8.5" y="8.5" width="11.5" height="12" rx="2"/><path d="M15.5 8.5V6a2 2 0 0 0-2-2H6a2 2 0 0 0-2 2v8.5a2 2 0 0 0 2 2h2.5"/>',
    left: '<path d="M19 12H5.5"/><path d="m11 6.5-5.5 5.5 5.5 5.5"/>',
    right: '<path d="M5 12h13.5"/><path d="m13 6.5 5.5 5.5-5.5 5.5"/>',
    up: '<path d="M12 19V5.5"/><path d="m6.5 11 5.5-5.5 5.5 5.5"/>',
    down: '<path d="M12 5v13.5"/><path d="m6.5 13 5.5 5.5 5.5-5.5"/>',
    clip: '<path d="M20 11.5l-7.8 7.8a5 5 0 0 1-7.1-7.1l8.5-8.5a3.3 3.3 0 0 1 4.7 4.7l-8.5 8.5a1.7 1.7 0 0 1-2.4-2.4l7.8-7.8"/>',
    term: '<rect x="3" y="4.5" width="18" height="15" rx="2.6"/><path d="m7.4 9.6 3 2.4-3 2.4M12.6 14.6h4"/>',
    joy: '<circle cx="12" cy="12" r="3.2"/><path d="m9.6 5.6 2.4-2.4 2.4 2.4M9.6 18.4l2.4 2.4 2.4-2.4M5.6 9.6 3.2 12l2.4 2.4M18.4 9.6l2.4 2.4-2.4 2.4"/>',
  };
  const icon = (name, s, sw) =>
    `<svg viewBox="0 0 24 24" width="${s || 20}" height="${s || 20}" fill="none" stroke="currentColor" stroke-width="${sw || 1.8}" stroke-linecap="round" stroke-linejoin="round">${P[name]}</svg>`;
  const esc = (s) => String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;');
  const el = (tag, cls, html) => { const e = document.createElement(tag); if (cls) e.className = cls; if (html != null) e.innerHTML = html; return e; };

  // ── 键 ──
  // k: 类名（ltr 字母 / fn 功能 / enter / ime / strip / joy …）；w: 定宽 dp；grow: 弹性比例；id: 供状态与标注定位
  function mkKey(k) {
    const e = el('div', 'key ' + (k.k || ''));
    if (k.id) e.dataset.id = k.id;
    e.style.flex = k.w != null ? `0 0 ${k.w}px` : `${k.grow || 1} 1 0`;
    let h = '';
    if (k.icon) h += icon(k.icon, k.is || 20);
    if (k.t != null) h += `<span class="lb">${esc(k.t)}</span>`;
    if (k.sub) h += `<span class="sub">${esc(k.sub)}</span>`;
    if (k.hint) h += `<span class="hint">${esc(k.hint)}</span>`;
    e.innerHTML = h;
    if (k.stack) e.classList.add('stack');
    return e;
  }
  function mkRow(keys, h, mt, cls) {
    const r = el('div', 'row' + (cls ? ' ' + cls : ''));
    r.style.height = h + 'px';
    if (mt) r.style.marginTop = mt + 'px';
    keys.forEach((k) => r.appendChild(mkKey(k)));
    return r;
  }
  const letters = (s, kw, extra, hints) => [...s].map((c, i) => Object.assign({ t: c, k: 'ltr', id: c, w: kw }, extra || {}, hints ? { hint: hints[i] } : {}));
  const unit = (kw, n) => n * kw + (n - 1) * GAP;

  // ── 方案 A：全键盘 + 两条工具行（361dp）──
  function schemeA(kb) {
    const areaW = W - PAD * 2, kw = (areaW - 9 * GAP) / 10;
    const tool = el('div', 'toolA'), left = el('div', 'left'), cluster = el('div', 'cluster');
    left.appendChild(mkRow([
      { t: 'Esc', id: 'esc' }, { t: 'Tab', id: 'tab' }, { t: 'Ctrl', id: 'ctrl', grow: 1.05 }, { t: 'Alt', id: 'alt' },
      { t: 'Shift', id: 'shift', grow: 1.2 }, { t: 'PgUp', id: 'pgup', grow: 1.1 }, { t: 'PgDn', id: 'pgdn', grow: 1.1 },
    ], 40));
    left.appendChild(mkRow([
      { t: 'Copy', id: 'copy', grow: 1 }, { t: 'Paste', id: 'paste', grow: 1.1 },
      { icon: 'newline', is: 15, t: 'Newline', id: 'nl', grow: 1.9 },
      { t: '^R', sub: 'history', stack: true, id: 'hist', grow: 1.05 },
      { icon: 'kbd', is: 21, k: 'ime', id: 'ime', grow: 1 },
    ], 40));
    [['Home', 'home'], ['up', 'up'], ['End', 'end'], ['left', 'left'], ['down', 'down'], ['right', 'right']].forEach(([a, id]) => {
      const k = P[a] ? mkKey({ icon: a, is: 18, id }) : mkKey({ t: a, id });
      k.style.flex = 'none';
      cluster.appendChild(k);
    });
    tool.appendChild(left); tool.appendChild(cluster); kb.appendChild(tool);
    kb.appendChild(mkRow([...'1234567890'].map((c, i) => ({ t: c, k: 'ltr num', id: c, w: kw, hint: '!@#$%^&*()'[i] })), 40, 6));
    kb.appendChild(mkRow(letters('qwertyuiop', kw), 50, 5));
    kb.appendChild(mkRow(letters('asdfghjkl', kw), 50, 5, 'center'));
    kb.appendChild(mkRow([{ icon: 'shift', id: 'shift' }, ...letters('zxcvbnm', kw), { icon: 'bksp', id: 'bksp' }], 50, 5));
    kb.appendChild(mkRow([
      { t: 'Sym', k: 'big', id: 'sym', w: unit(kw, 1.45) }, { t: '/', k: 'ltr', id: '/', w: kw }, { t: '-', k: 'ltr', id: '-', w: kw },
      { t: 'space', k: 'ltr space', id: 'space' }, { t: '.', k: 'ltr', id: '.', w: kw },
      { icon: 'enter', is: 22, k: 'enter', id: 'enter', w: unit(kw, 1.9) },
    ], 50, 5));
  }

  // ── 方案 B：终端紧凑型（210dp）──
  function schemeB(kb) {
    const areaW = W - PAD * 2 - 52 - 6, kw = (areaW - 9 * GAP) / 10;
    const wrap = el('div', 'bwrap'), left = el('div', 'left'), rcol = el('div', 'rcol');
    left.appendChild(mkRow(letters('qwertyuiop', kw, { k: 'ltr small' }, '1234567890'), 46));
    left.appendChild(mkRow(letters('asdfghjkl', kw, { k: 'ltr small' }), 46, 0, 'center'));
    left.appendChild(mkRow([{ icon: 'shift', id: 'shift', is: 19 }, ...letters('zxcvbnm', kw, { k: 'ltr small' }), { icon: 'bksp', id: 'bksp', is: 19 }], 46));
    left.appendChild(mkRow([
      { t: 'Sym', id: 'sym', w: 34 }, { icon: 'kbd', is: 19, k: 'ime', id: 'ime', w: 32 }, { icon: 'paste', is: 18, id: 'paste', w: 32 },
      { t: 'space', k: 'ltr space', id: 'space' },
      { icon: 'joy', is: 24, k: 'joy', id: 'joy', w: 58 },
      { icon: 'newline', is: 18, id: 'nl', w: 40 },
      { icon: 'enter', is: 21, k: 'enter', id: 'enter', w: 46 },
    ], 46));
    [['Esc', 'esc'], ['Tab', 'tab'], ['Ctrl', 'ctrl'], ['Alt', 'alt']].forEach(([t, id]) => rcol.appendChild(mkKey({ t, id })));
    wrap.appendChild(left); wrap.appendChild(rcol); kb.appendChild(wrap);
  }

  // ── 方案 C：全键盘 + 可翻页符号行（316dp）──
  const STRIP = [
    [...'~/|\\{}[]()<>$'],
    [...'#&*!?-_=+:;\'"'],
    ['Home', 'End', 'PgUp', 'PgDn', 'Ins', 'Del', '^R', 'Copy'],
  ];
  function stripRow(page) {
    const s = el('div', 'strip');
    STRIP[page].forEach((c) => s.appendChild(mkKey({ t: c, k: 'strip', id: c })));
    if (page === 2) s.querySelectorAll('.key').forEach((k) => { k.style.fontSize = '11px'; k.style.fontWeight = 500; });
    return s;
  }
  function schemeC(kb, o) {
    const page = (o && o.page) || 0;
    const areaW = W - PAD * 2, kw = (areaW - 9 * GAP) / 10;
    kb.appendChild(stripRow(page));
    kb.appendChild(el('div', 'dots', STRIP.map((_, i) => `<i class="${i === page ? 'on' : ''}"></i>`).join('')));
    kb.appendChild(mkRow([
      { t: 'Esc', id: 'esc', w: kw }, { t: 'Tab', id: 'tab', w: kw }, { t: 'Ctrl', id: 'ctrl', w: kw }, { t: 'Alt', id: 'alt', w: kw },
      { icon: 'left', is: 18, id: 'left', w: kw }, { icon: 'up', is: 18, id: 'up', w: kw }, { icon: 'down', is: 18, id: 'down', w: kw }, { icon: 'right', is: 18, id: 'right', w: kw },
      { icon: 'paste', is: 19, id: 'paste', w: kw }, { icon: 'kbd', is: 21, k: 'ime', id: 'ime', w: kw },
    ], 40));
    kb.appendChild(mkRow(letters('qwertyuiop', kw, null, '1234567890'), 50, 6));
    kb.appendChild(mkRow(letters('asdfghjkl', kw), 50, 5, 'center'));
    kb.appendChild(mkRow([{ icon: 'shift', id: 'shift' }, ...letters('zxcvbnm', kw), { icon: 'bksp', id: 'bksp' }], 50, 5));
    kb.appendChild(mkRow([
      { t: 'Sym', k: 'big', id: 'sym', w: unit(kw, 1.45) },
      { icon: 'newline', is: 19, id: 'nl', w: unit(kw, 1.25) },
      { t: 'space', k: 'ltr space', id: 'space' }, { t: '.', k: 'ltr', id: '.', w: kw },
      { icon: 'enter', is: 22, k: 'enter', id: 'enter', w: unit(kw, 1.9) },
    ], 50, 5));
  }
  const SCHEMES = { A: schemeA, B: schemeB, C: schemeC };

  function buildKeyboard(scheme, state) {
    const kb = el('div', 'kb kb' + scheme);
    SCHEMES[scheme](kb, state);
    state = state || {};
    for (const cls of ['armed', 'locked', 'pressed', 'disabled']) {
      (state[cls] || []).forEach((id) => kb.querySelectorAll(`[data-id="${CSS.escape(id)}"]`).forEach((k) => k.classList.add(cls)));
    }
    return kb;
  }

  // ── 终端内容 ──
  const PS = (path) => `<i class="g">ywr@host</i>:<i class="b">${path}</i>$ `;
  const CUR = '<i class="cur"> </i>';
  // 选择场景里被选中的那条路径：按 52 列硬折行，和真终端一样
  const SEL_PATH = './feature/terminal/src/main/java/com/ywr/farport/feature/terminal/KeyBarConfig.kt';
  const SEL_PATH2 = './feature/terminal/src/test/java/com/ywr/farport/feature/terminal/KeyBarConfigTest.kt';
  const TERM = {
    base: [
      PS('~') + 'uname -sr',
      'Linux 7.0.0-22-generic',
      PS('~') + "df -h / | awk 'NR==2 {print $4, $5}'",
      '38G 61%',
      PS('~') + 'cd ~/dev/farport &amp;&amp; git status -sb',
      '## <i class="g">main</i>...<i class="r">origin/main</i>',
      ' <i class="r">M</i> android/docs/terminal-keys.md',
      '<i class="r">??</i> android/docs/design/terminal-keyboard/',
      PS('~/dev/farport') + 'ls android/',
      'AGENTS.md      build.gradle.kts  <i class="b">feature/</i>',
      'DECISIONS.md   <i class="b">core/</i>             <i class="g">gradlew</i>',
      'THIRD_PARTY.md <i class="b">docs/</i>             <i class="b">tools/</i>',
      '<i class="b">app/</i>           <i class="b">gradle/</i>',
      PS('~/dev/farport') + 'ps -o pid,comm | head -3',
      '    PID COMMAND',
      '  41207 bash',
      '  41688 ps',
      PS('~/dev/farport') + CUR,
    ],
    ai: [
      PS('~/dev/farport') + 'claude',
      '',
      { box: ['<i class="p">*</i> <i class="bd">Welcome to Claude Code</i>', '  <i class="d">/help for help · cwd: ~/dev/farport</i>'], cls: 'p' },
      '',
      '<i class="d">&gt; where is the terminal key bar drawn?</i>',
      '',
      '<i class="g">●</i> It is the private KeyBar composable in',
      '  feature/terminal/…/TerminalScreen.kt:389,',
      '  drawn right above the system keyboard.',
      '',
      { box: ['&gt; Make it a standalone in-app keyboard panel:', '  - keep the sticky Ctrl/Alt behaviour' + CUR], id: 'prompt' },
      '  <i class="d">? for shortcuts</i>',
    ],
    ctrlc: [
      PS('~') + 'while :; do date +%T; sleep 1; done',
      '09:41:03', '09:41:04', '09:41:05', '09:41:06', '09:41:07', '09:41:08', '09:41:09', '09:41:10', '09:41:11',
      CUR,
    ],
    repeat: [
      PS('~') + 'cd ~/dev/farport',
      PS('~/dev/farport') + 'rsync -av --delete andr<i class="cur">o</i>id/',
      'docs/ sh-dev:/srv/backup/farport-docs/',
    ],
    popup: [
      PS('~') + 'cd ~/dev/farport/android/docs',
      PS('~/dev/farport/android/docs') + 'ls',
      '<i class="b">design/</i>      m1-terminal.md  terminal-keys.md',
      '<i class="b">m2-shots/</i>    m2-files.md     testing.md',
      PS('~/dev/farport/android/docs') + 'less ' + CUR,
    ],
    selection: [
      PS('~/dev/farport') + 'cd android',
      PS('~/dev/farport/android') + './gradlew :app:asse\\',
      '&gt; mbleDebug',
      '<i class="bd">&gt; Task :core:base:compileDebugKotlin</i> UP-TO-DATE',
      '<i class="bd">&gt; Task :feature:files:compileDebugKotlin</i> UP-TO-DATE',
      '<i class="bd">&gt; Task :feature:terminal:compileDebugKotlin</i> <i class="r">FAILED</i>',
      '<i class="r">e:</i> file:///home/ywr/dev/farport/android/feature/',
      'terminal/src/main/java/com/ywr/farport/feature/',
      'terminal/KeyBarConfig.kt:88:17 Unresolved reference',
      "'KeyPanel'.",
      '',
      '<i class="r">FAILURE: Build failed with an exception.</i>',
      '',
      '* What went wrong:',
      "Execution failed for task ':feature:terminal:",
      "compileDebugKotlin'.",
      '',
      '<i class="r">BUILD FAILED</i> in 14s',
      PS('~/dev/farport/android') + "find . -name 'KeyB*'",
      SEL_PATH.slice(0, 19) + '<i class="sel" id="sel0">' + SEL_PATH.slice(19, COLS) + '</i>',
      '<i class="sel" id="sel1">' + SEL_PATH.slice(COLS) + '</i>',
      SEL_PATH2.slice(0, COLS),
      SEL_PATH2.slice(COLS),
      PS('~/dev/farport/android') + CUR,
    ],
  };

  function buildTerm(lines) {
    const t = el('div', 'term');
    const add = (html, parent) => {
      const ln = el('div', 'ln', html === '' ? ' ' : html);
      parent.appendChild(ln);
      if (ln.textContent.length > COLS) ln.classList.add('over');   // 超列宽的行涂成洋红，出图前肉眼能发现
    };
    lines.forEach((l) => {
      if (typeof l === 'string') return add(l, t);
      const b = el('div', 'box' + (l.cls ? ' ' + l.cls : ''));
      if (l.id) b.id = l.id;
      l.box.forEach((x) => add(x, b));
      t.appendChild(b);
    });
    return t;
  }

  // ── 场景：键盘状态 + 终端内容 + 浮层 + 标注 ──
  // anno: { to: 选择器或 [x,y], tp: 目标框内的落点比例, x/y: 标注块左上角（dp）, html }
  const SCENES = {
    base: { term: 'base' },
    ai: {
      term: 'ai',
      anno: [
        { legend: true, x: 128, y: 3 },
        { to: '#prompt .cur', tp: [0.5, 1], x: 236, y: 306, html: '第 2 行行尾，<b>还没提交</b>' },
        { to: '[data-id="nl"]', tp: [0.5, 0.05], x: 6, y: 334, w: 200, html: '<b>Newline</b>：在 claude / codex 里发 <code>ESC CR</code>（1B 0D）→ <b>另起一行，不提交</b>' },
        { to: '[data-id="enter"]', tp: [0.5, 0.05], x: 212, y: 334, w: 194, html: '<b>Enter</b>：发 <code>CR</code>（0D）→ <b>提交</b>整段 prompt；在 shell 里就是执行命令' },
        { x: 96, y: 392, w: 268, html: '<b>现存 bug（v1.5.2）</b>：Shift+Enter 实际发的是 <code>0D</code>，在 AI CLI 里会<b>误提交</b>。新键盘换行只走 Newline 键' },
        { x: 96, y: 448, w: 268, html: '<b>Newline 随前台程序变</b>：bash / zsh 提示符下发 <code>\\</code> + <code>CR</code>（续行）；认不出的全屏程序里<b>置灰、不发字节</b>。绝不发 <code>LF</code>（bash 会直接执行）' },
        { x: 96, y: 506, w: 268, html: '<b>Paste</b>：多行走 bracketed paste，整段进输入框，不会逐行提交' },
      ],
    },
    selection: {
      term: 'selection', copy: true, overlay: 'selection',
      anno: [
        { legend: true, x: 128, y: 3 },
        { to: '.chrome .ttl', tp: [0.5, 0.9], x: 8, y: 243, w: 400, html: '现状问题（不是键盘带来的）：选中后顶栏多出「复制」，标题被挤成 sh-…' },
        { x: 150, y: 128, w: 256, html: '<b>已知限制</b>：前台程序开了鼠标跟踪（tmux、vim、部分 TUI）时，滚动手势归程序，<b>选区不跟程序内滚动</b>' },
        { to: '.float', tp: [0.5, 0], x: 150, y: 296, html: '<b>复制浮层</b>贴着选区上方；选区贴到终端顶部时翻到下方，但<b>永远不越过键盘上沿</b>' },
        { to: '.handle.e', tp: [0.8, 0.8], x: 262, y: 492, html: '手柄只在终端区内活动；终端底部留 <b>24dp</b> 给手柄，不压键帽' },
        { to: '.kb', tp: [0.12, 0.012], x: 8, y: 500, html: '选择期间<b>键盘不收起、不变暗</b>；按任意键 = 取消选择并照常输入' },
      ],
    },
    ctrlc: {
      term: 'ctrlc', state: { armed: ['ctrl'], pressed: ['c'] }, overlay: 'ctrlc',
      anno: [
        { legend: true, x: 128, y: 3 },
        { to: '[data-id="ctrl"]', tp: [0.5, 0.08], x: 8, y: 396, html: '① <b>单击 Ctrl</b>：点亮，只作用下一个键' },
        { to: '.pop', tp: [0.5, 0], x: 150, y: 444, html: '② <b>按住 C</b>：预览气泡显示将要发出的组合 <code>^C</code>，C 键本身是按下态' },
        { x: 196, y: 500, html: '③ 松手发出 <code>0x03</code>，Ctrl 自动熄灭。<br><b>双击</b> Ctrl 才锁存（描边 + 下横线）' },
      ],
    },
    repeat: {
      term: 'repeat', state: { pressed: ['left'] }, overlay: 'repeat',
      anno: [
        { legend: true, x: 128, y: 3 },
        { to: '.term .cur', tp: [0.5, 1], x: 150, y: 150, html: '光标正在一格一格往左走' },
        { to: '.pop.badge', tp: [0.75, 0], x: 150, y: 470, html: '<b>长按连发</b>：按住 <b>350 ms</b> 后开始，每 <b>50 ms</b> 一次（20 次/秒）；计数气泡只在连发时出现' },
        { x: 8, y: 400, html: '手指滑出键帽或抬起即停。<br>Backspace、方向键、PgUp/PgDn 都按这套节奏连发' },
      ],
    },
    popup: {
      term: 'popup', state: { pressed: ['/'] }, overlay: 'popup',
      anno: [
        { legend: true, x: 128, y: 3 },
        { to: '.pop.alts', tp: [1, 0.5], x: 226, y: 470, html: '<b>长按 300 ms</b> 弹出备选；手指不抬、横向滑到要的那格，松手即输入' },
        { to: '.pop.alts .on', tp: [0.5, 0], x: 60, y: 420, html: '当前选中 <code>../</code>（强调色底）' },
        { x: 8, y: 340, html: '被长按的 <code>/</code> 保持按下态，圆圈是手指现在的位置。<br>备选气泡允许盖住终端最下面两行，但不盖光标所在行' },
      ],
    },
    joystick: {
      term: 'repeat', state: { pressed: ['joy'] }, overlay: 'joystick',
      anno: [
        { legend: true, x: 128, y: 3 },
        { to: '.joyhud', tp: [0.2, 0.12], x: 8, y: 560, html: '<b>摇杆</b>：按住后拇指往哪边滑就发哪个方向键；滑过 <b>12dp</b> 触发，保持不放按 50 ms 连发' },
        { to: '.joyhud .on', tp: [0.5, 0], x: 216, y: 612, html: '当前方向点亮；回到中心即停' },
      ],
    },
  };

  const rectIn = (node, root) => {
    const a = node.getBoundingClientRect(), b = root.getBoundingClientRect(), s = b.width / W;
    return { x: (a.left - b.left) / s, y: (a.top - b.top) / s, w: a.width / s, h: a.height / s };
  };

  function overlays(kind, phone, ovl) {
    const q = (s) => phone.querySelector(s);
    const key = (id) => rectIn(q(`.kb [data-id="${CSS.escape(id)}"]`), phone);
    const put = (node, x, y, w, h) => { node.style.left = x + 'px'; node.style.top = y + 'px'; if (w != null) node.style.width = w + 'px'; if (h != null) node.style.height = h + 'px'; ovl.appendChild(node); return node; };
    if (kind === 'ctrlc') {
      const r = key('c');
      put(el('div', 'pop', '^C'), r.x + r.w / 2 - 27, r.y - 62, 54, 56);
    } else if (kind === 'repeat') {
      const r = key('left'), cx = r.x + r.w / 2, cy = r.y + r.h / 2;
      put(el('div', 'finger'), cx - 23, cy - 19, 46, 46);
      put(el('div', 'pop badge', '← ×14'), cx - 30, r.y - 32, 60, 26);
    } else if (kind === 'popup') {
      const r = key('/');
      const p = el('div', 'pop alts', ['./', '../', '~/', '//'].map((a, i) => `<span class="${i === 1 ? 'on' : ''}">${a}</span>`).join(''));
      put(p, Math.max(6, r.x - 8), r.y - 60);
      const on = rectIn(p.querySelector('.on'), phone);
      put(el('div', 'finger'), on.x + on.w / 2 - 23, r.y - 4, 46, 46);
    } else if (kind === 'joystick') {
      const r = key('joy'), cx = r.x + r.w / 2, cy = r.y + r.h / 2 - 24;
      const hud = put(el('div', 'joyhud'), cx - 50, cy - 50, 100, 100);
      const dirs = { up: [35, 3], down: [35, 67], left: [3, 35], right: [67, 35] };
      Object.keys(dirs).forEach((d) => { const n = el('div', 'dir' + (d === 'right' ? ' on' : ''), icon(d, 18)); n.style.left = dirs[d][0] + 'px'; n.style.top = dirs[d][1] + 'px'; hud.appendChild(n); });
      const knob = el('div', 'knob'); knob.style.left = '41px'; knob.style.top = '33px'; hud.appendChild(knob);
      put(el('div', 'pop badge', '→ ×6'), cx - 30, cy - 84, 60, 26);
    } else if (kind === 'selection') {
      const a = rectIn(q('#sel0'), phone), b = rectIn(q('#sel1'), phone);
      put(el('div', 'handle s'), a.x - 18, a.y + a.h);
      put(el('div', 'handle e'), b.x + b.w, b.y + b.h);
      const f = el('div', 'float', '<span>复制</span><i></i><span>全选</span>');
      put(f, 0, a.y - 48);
      f.style.left = Math.min(a.x + a.w / 2 - f.offsetWidth / 2, W - f.offsetWidth - 8) + 'px';
    }
  }

  function annotate(list, phone) {
    const layer = el('div', 'anno');
    const NS = 'http://www.w3.org/2000/svg';
    const svg = document.createElementNS(NS, 'svg');
    layer.appendChild(svg); phone.appendChild(layer);
    list.forEach((a) => {
      if (a.legend) {
        const c = el('div', 'chip legend', '粉色 = 设计标注，不是界面');
        c.style.left = a.x + 'px'; c.style.top = a.y + 'px'; layer.appendChild(c); return;
      }
      const chip = el('div', 'chip', a.html);
      chip.style.left = a.x + 'px'; chip.style.top = a.y + 'px';
      if (a.w) chip.style.maxWidth = a.w + 'px';
      layer.appendChild(chip);
      if (!a.to) return;
      const c = rectIn(chip, phone);
      const t = Array.isArray(a.to) ? { x: a.to[0], y: a.to[1], w: 0, h: 0 } : rectIn(phone.querySelector(a.to), phone);
      const tp = a.tp || [0.5, 0.5];
      const tx = t.x + t.w * tp[0], ty = t.y + t.h * tp[1];
      const sx = Math.min(Math.max(tx, c.x + 6), c.x + c.w - 6);
      const sy = ty < c.y ? c.y : ty > c.y + c.h ? c.y + c.h : Math.min(Math.max(ty, c.y), c.y + c.h);
      const line = document.createElementNS(NS, 'line');
      line.setAttribute('x1', sx); line.setAttribute('y1', sy); line.setAttribute('x2', tx); line.setAttribute('y2', ty);
      line.setAttribute('stroke', '#FF5CA8'); line.setAttribute('stroke-width', 1.2); line.setAttribute('stroke-dasharray', '3 2.5');
      const dot = document.createElementNS(NS, 'circle');
      dot.setAttribute('cx', tx); dot.setAttribute('cy', ty); dot.setAttribute('r', 2.6); dot.setAttribute('fill', '#FF5CA8');
      svg.appendChild(line); svg.appendChild(dot);
    });
  }

  const SYS_R = '<svg width="16" height="12" viewBox="0 0 16 12" fill="currentColor"><path d="M8 11.2 1 3.6a10 10 0 0 1 14 0z"/></svg>' +
    '<svg width="9" height="13" viewBox="0 0 9 13" fill="currentColor"><path d="M3 0h3v1.3h1.6c.8 0 1.4.6 1.4 1.4v8.9c0 .8-.6 1.4-1.4 1.4H1.4C.6 13 0 12.4 0 11.6V2.7c0-.8.6-1.4 1.4-1.4H3z"/></svg>';
  const NAV = '<svg width="18" height="18" viewBox="0 0 18 18" fill="currentColor"><path d="M14.5 2.2v13.6L3 9z"/></svg>' +
    '<svg width="18" height="18" viewBox="0 0 18 18" fill="currentColor"><circle cx="9" cy="9" r="7"/></svg>' +
    '<svg width="18" height="18" viewBox="0 0 18 18" fill="currentColor"><rect x="2.5" y="2.5" width="13" height="13" rx="2"/></svg>';

  function phone(host, o) {
    const sc = SCENES[o.scene || 'base'];
    const p = el('div', 'phone ' + (o.theme || 'dark'));
    p.appendChild(el('div', 'sys', `<div class="l"><span>9:41</span>${icon('term', 13, 2)}</div><div class="r">${SYS_R}</div>`));
    p.appendChild(el('div', 'chrome',
      `<div class="btn">‹</div><div class="lead">${icon('term', 24, 1.7)}<span class="dot"></span></div>` +
      `<div class="ttl"><b>sh-dev</b><i>已连接 · RTT 23 ms</i></div>` +
      (sc.copy ? '<div class="btn">复制</div>' : '') +
      `<div class="btn">文件</div><div class="btn">${icon('clip', 22)}</div><div class="btn">A−</div><div class="btn">A+</div><div class="btn">关闭</div>`));
    p.appendChild(buildTerm(TERM[sc.term]));
    p.appendChild(buildKeyboard(o.scheme || 'C', sc.state));
    p.appendChild(el('div', 'nav', NAV));
    const scale = o.scale || 2.625;
    p.style.transform = `scale(${scale})`;
    host.style.width = W * scale + 'px'; host.style.height = H * scale + 'px'; host.style.overflow = 'hidden';
    host.appendChild(p);
    const ovl = el('div', 'ovl'); p.appendChild(ovl);
    if (sc.overlay) overlays(sc.overlay, p, ovl);
    if (sc.anno && !o.noAnno) annotate(sc.anno, p);
    return p;
  }

  function keyboard(host, o) {
    const w = el('div', (o.theme || 'dark'));
    w.style.width = W + 'px';
    w.appendChild(buildKeyboard(o.scheme, o.state));
    host.appendChild(w);
    return w;
  }

  window.FarportKb = { phone, keyboard, mkKey, stripRow, icon, W, H, STRIP };
})();
