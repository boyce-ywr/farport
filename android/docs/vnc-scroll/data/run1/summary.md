| 指标 | 修复前 p50 / p90 | 修复后 p50 / p90 |
| --- | --- | --- |
| 手指起滑 → 第一批滚轮发出 | 33 / 67 ms | 0 / 0 ms |
| A 事件 → PointerEvent 上线 | 6 / 6 ms | 6 / 6 ms |
| B 上线 → 收到 FBU（Mac 出帧 + 链路） | 147 / 166 ms | 154 / 176 ms |
| C 收到 FBU → 画出 | 127 / 164 ms | 126 / 170 ms |
| 　其中等网络数据 | 60 / 85 ms | 62 / 103 ms |
| 　其中解码 | 24 / 24 ms | 24 / 24 ms |
| D 画出 → 上屏 | 65 / 66 ms | 65 / 66 ms |
| 事件 → 上屏（第一批） | 338 / 405 ms | 338 / 412 ms |
| **手指起滑 → 画面第一次动（上屏）** | 404 / 412 ms | 338 / 412 ms |
| 每次滑动发出的格数（手指在屏上） | 5 | 454 |
| 每次滑动发出的格数（含惯性） | 10 | 908 |
| 滚动中 Mac 两次大更新的间隔 | 245 ms | 212 ms |
| 大更新每次字节 | 303 KB | 303 KB |
| 单指移动：事件 → 本地指针上屏 | 71 / 118 ms | 71 / 123 ms |
| 两指慢速滑 400 px（无惯性）→ 屏上内容移动 | 4 px（0.01 倍） | 388 px（0.97 倍） |

Mac 端（JVM 直连探针，同一隧道）：

```
info w=1920 h=1080 quality=Low rtt=274 at=600,600 kick=move
notch n=1 btn=4 px=-1 first_ms=259 updates=1
notch n=1 btn=5 px=1 first_ms=219 updates=1
notch n=4 btn=4 px=-4 first_ms=245 updates=1
notch n=4 btn=5 px=4 first_ms=162 updates=1
notch n=16 btn=4 px=-16 first_ms=236 updates=1
notch n=16 btn=5 px=16 first_ms=233 updates=1
notch n=64 btn=4 px=-64 first_ms=256 updates=1
notch n=64 btn=5 px=64 first_ms=472 updates=1
stream rep=0 btn=4 rate=60 per=8 dur=400 notches=200 px=-200 first_ms=312 lag_p50=390 lag_p90=617 end_ms=534 updates=3 gaps_ms=179/443 recv_ms=4 kBps=260
stream rep=1 btn=5 rate=60 per=8 dur=400 notches=200 px=200 first_ms=294 lag_p50=348 lag_p90=418 end_ms=331 updates=3 gaps_ms=174/263 recv_ms=5 kBps=506
stream rep=2 btn=4 rate=60 per=8 dur=400 notches=200 px=-200 first_ms=288 lag_p50=343 lag_p90=792 end_ms=725 updates=3 gaps_ms=205/632 recv_ms=14 kBps=775
stream rep=3 btn=5 rate=60 per=8 dur=400 notches=200 px=200 first_ms=198 lag_p50=275 lag_p90=379 end_ms=667 updates=4 gaps_ms=160/220/488 recv_ms=7 kBps=902
stream rep=4 btn=4 rate=60 per=8 dur=400 notches=200 px=-200 first_ms=262 lag_p50=317 lag_p90=398 end_ms=251 updates=3 gaps_ms=236/153 recv_ms=1 kBps=494
stream rep=5 btn=5 rate=60 per=8 dur=400 notches=200 px=200 first_ms=283 lag_p50=377 lag_p90=451 end_ms=351 updates=3 gaps_ms=244/224 recv_ms=2 kBps=463
stream rep=6 btn=4 rate=60 per=8 dur=400 notches=200 px=-200 first_ms=241 lag_p50=302 lag_p90=375 end_ms=760 updates=4 gaps_ms=184/210/525 recv_ms=31 kBps=579
stream rep=7 btn=5 rate=60 per=8 dur=400 notches=200 px=200 first_ms=254 lag_p50=316 lag_p90=421 end_ms=387 updates=3 gaps_ms=262/271 recv_ms=2 kBps=595
stream rep=8 btn=4 rate=60 per=8 dur=400 notches=200 px=-200 first_ms=262 lag_p50=406 lag_p90=844 end_ms=744 updates=3 gaps_ms=244/638 recv_ms=19 kBps=545
stream rep=9 btn=5 rate=60 per=8 dur=400 notches=200 px=200 first_ms=273 lag_p50=270 lag_p90=337 end_ms=203 updates=3 gaps_ms=180/151 recv_ms=2 kBps=447
```

