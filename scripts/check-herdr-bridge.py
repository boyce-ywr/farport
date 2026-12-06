import base64
import fcntl
import json
import os
import pty
import select
import shlex
import shutil
import struct
import subprocess
import termios
import time
import uuid
from pathlib import Path


def check():
    session = 'fp-bridge-' + uuid.uuid4().hex[:12]
    payload = base64.b64encode(('Farport 桥接\n' + session).encode())
    expected = b'\x1b]52;c;' + payload + b'\x07'
    ssh = ['-T', '-o', 'StrictHostKeyChecking=yes', '-o', 'BatchMode=yes', '-o', 'ConnectTimeout=5', '127.0.0.1']
    remote = f'export PATH="$PATH:/opt/homebrew/bin:/usr/local/bin:$HOME/.local/bin:$HOME/.cargo/bin"; exec herdr --session {session}'
    helper = Path(__file__).resolve().parents[1] / 'Sources/OpenSSHBackend/Resources/herdr-client.pl'
    executable = shutil.which('herdr')
    if not executable:
        raise RuntimeError('本机未安装 herdr')
    environment = {key: value for key, value in os.environ.items() if not key.startswith('HERDR_')}
    master, slave = pty.openpty()
    fcntl.ioctl(slave, termios.TIOCSWINSZ, struct.pack('HHHH', 32, 140, 0, 0))
    client = subprocess.Popen(['/usr/bin/perl', helper, executable, json.dumps(['loopback', session]), *ssh, remote + ' remote-client-bridge'],
                              stdin=slave, stdout=slave, stderr=slave, env=dict(environment, TERM='xterm-256color'), start_new_session=True)
    os.close(slave)
    try:
        deadline = time.monotonic() + 20
        received = b''
        sent = False
        while time.monotonic() < deadline and client.poll() is None:
            if not select.select([master], [], [], 0.5)[0]:
                continue
            chunk = os.read(master, 65536)
            if not chunk:
                break
            received = (received + chunk)[-131072:]
            if expected in received:
                print('PASS · 本地 herdr 客户端经 SSH -T 回环桥收到真实 OSC 52，中文和换行逐字节一致（非 Windows 真机）')
                return
            if not sent and b'\x1b[' in received:
                command = "printf '\\033]52;c;%s\\007' '" + payload.decode() + "'"
                pane_list = subprocess.run(['/usr/bin/ssh', *ssh, remote + ' pane list'], capture_output=True, timeout=5)
                if pane_list.returncode == 0:
                    panes = json.loads(pane_list.stdout)['result']['panes']
                    if panes:
                        subprocess.run(['/usr/bin/ssh', *ssh, remote + ' pane run ' + shlex.quote(panes[0]['pane_id']) + ' ' + shlex.quote(command)], check=True, stdout=subprocess.DEVNULL, timeout=5)
                        sent = True
        raise RuntimeError('未收到测试窗格的 OSC 52')
    finally:
        if client.poll() is None:
            client.terminate()
            try:
                client.wait(timeout=3)
            except subprocess.TimeoutExpired:
                client.kill()
                client.wait()
        os.close(master)
        for operation in ['stop', 'delete']:
            subprocess.run(['/usr/bin/ssh', *ssh, remote + f' session {operation} {session} --json'], stdout=subprocess.DEVNULL, timeout=8, check=True)


if __name__ == '__main__':
    check()
