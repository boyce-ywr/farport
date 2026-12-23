//! vendor 里声音后端的 Farport 补丁：按服务端时间戳判断声音块晚到多少，网络卡顿后丢掉迟到的部分。
#![cfg(windows)]

use std::time::Duration;

use ironrdp_rdpsnd_native::cpal::{LateAudio, late_frames};

const MS: fn(u64) -> Duration = Duration::from_millis;

#[test]
fn blocks_on_schedule_are_not_late_and_jitter_is_measured_from_the_fastest() {
    let mut late = LateAudio::default();
    // 每 23 ms 一块，传输 5 到 25 ms 不等：最快那块算准点。
    let transit = [10, 5, 25, 12, 5, 20];
    let lateness: Vec<u64> = transit.iter().enumerate().map(|(index, delay)| late.observe(MS(1000 + index as u64 * 23 + delay), 50_000 + index as u32 * 23).as_millis() as u64).collect();
    assert_eq!(lateness, [0, 0, 20, 7, 0, 15]);
}

#[test]
fn a_stall_makes_the_held_blocks_late_by_what_they_waited() {
    let mut late = LateAudio::default();
    for index in 0..10u64 {
        assert_eq!(late.observe(MS(index * 23), index as u32 * 23), Duration::ZERO);
    }
    // 第 10 到 22 块卡了 300 ms，到 530 ms 一起到。
    let burst: Vec<u64> = (10..23u64).map(|index| late.observe(MS(530), index as u32 * 23).as_millis() as u64).collect();
    assert_eq!(burst[0], 300);
    assert!(burst.windows(2).all(|pair| pair[1] + 23 == pair[0]), "{burst:?}");
}

#[test]
fn sixteen_bit_timestamps_wrap_and_a_slow_server_clock_is_absorbed() {
    let mut late = LateAudio::default();
    assert_eq!(late.observe(MS(0), 65_530), Duration::ZERO);
    assert_eq!(late.observe(MS(23), 17), Duration::ZERO, "65530 + 23 回绕到 17");
    // 服务端时钟每秒慢 0.5 ms：参照每秒上浮 1 ms，一直不算迟到。
    let mut late = LateAudio::default();
    for second in 0..120u64 {
        assert_eq!(late.observe(MS(second * 1000), (second * 1000 - second / 2) as u32), Duration::ZERO, "{second}");
    }
}

#[test]
fn a_timestamp_jump_is_a_new_clock_not_a_stall() {
    let mut late = LateAudio::default();
    late.observe(MS(1000), 900_000);
    // 服务端时间戳往回跳了 15 分钟：不能当作晚到 15 分钟。
    assert_eq!(late.observe(MS(1023), 23), Duration::ZERO);
    assert_eq!(late.observe(MS(1046), 46), Duration::ZERO);
}

#[test]
fn late_audio_is_trimmed_back_to_the_target_but_never_below_it() {
    // 帧数按 44.1 kHz：目标 60 ms = 2646 帧，一块 1024 帧。
    let (target, block) = (2646, 1024);
    // 缓冲还没到目标：迟到块整块留着，先把缓冲垫起来。
    assert_eq!(late_frames(13_000, 0, block, target), 0);
    assert_eq!(late_frames(13_000, 2000, block, target), 2000 + block - target);
    // 缓冲已到目标：迟到太多的块整块丢。
    assert_eq!(late_frames(13_000, target, block, target), block);
    // 只晚一点：只丢多出的那段。
    assert_eq!(late_frames(300, target, block, target), 300);
    // 没晚到、缓冲在目标以内：不丢。
    assert_eq!(late_frames(0, target - block, block, target), 0);
}
