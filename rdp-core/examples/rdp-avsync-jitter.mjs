// 回环抖动代理：127.0.0.1:<listen> → 127.0.0.1:3389。服务端到客户端方向按档位加延迟，保持顺序（像 TCP 的队头阻塞）。
import net from 'node:net';
const [listen = 13389, profile = 'wan'] = process.argv.slice(2);
let nextStall = Date.now() + 3000;
const delay = () => {
  if (profile === 'none') return 0;
  if (profile === 'stall') {
    const now = Date.now();
    if (now >= nextStall) { nextStall = now + 5000; return 300; }
    return 0;
  }
  let d = 20 + Math.random() * 30;
  if (profile === 'bad' && Math.random() < 0.02) d += 150;
  return d;
};
let chunks = 0, spikes = 0;
net.createServer((client) => {
  const server = net.connect(3389, '127.0.0.1');
  let last = 0, timer = null;
  const queue = [];
  const pump = () => {
    timer = null;
    while (queue.length && queue[0].at <= Date.now()) client.write(queue.shift().data);
    if (queue.length) timer = setTimeout(pump, Math.max(1, queue[0].at - Date.now()));
  };
  server.on('data', (data) => {
    const d = delay(); chunks++; if (d > 100) spikes++;
    const at = Math.max(last, Date.now() + d); last = at;
    queue.push({ at, data });
    if (!timer) timer = setTimeout(pump, Math.max(1, at - Date.now()));
  });
  client.on('data', (data) => server.write(data));
  const end = () => { client.destroy(); server.destroy(); };
  client.on('error', end); server.on('error', end); client.on('close', end); server.on('close', end);
}).listen(Number(listen), '127.0.0.1', () => console.log(`jitter ${profile} on ${listen}`));
setInterval(() => console.log(`chunks ${chunks} spikes ${spikes}`), 10000);
