#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
情绪 V/A 改造方案的**离线模拟器**（零真机重扫，零风险）。

在本地拉下来的音频样本上模拟三步改造的组合效果，输出可量化的分布对比表：

  A  arousal → 绝对响度包络（RMS → dB → 固定映射）
  B  valence → 零点/斜率标定  v' = (v - B) / S
  C  锚点重标定（在 A/B 之后的输出分布上做 k-means + 1-1 匹配）

用法:
    python tools/emotion_sim.py --db melody.db --audio <音频目录> [--out report.md]

音频目录里放 `<songId>.<ext>` 形式的样本文件（用 adb 从设备拉取）。
投票逻辑复用 emotion_diag.py（与 core/model/EmotionGroup.kt 保持一致），
改那边要同步改这里。

判据见 docs/architecture/EMOTION_VA_UPGRADE.md §2。
"""
import argparse
import collections
import io
import json
import math
import os
import selectors
import sqlite3
import subprocess
import sys
import time

import numpy as np

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from emotion_diag import (  # noqa: E402
    AUTO, AUTO_ANCHOR, AUTO_IDX, GROUPS, HEADLINES, LOW_CONF, MAX_TAGS, MIN_RATIO,
    format_optional, kmeans, parse_curve_json, sorted_group_order,
)
from emotion_mirror import adjusted_curve, connect_readonly  # noqa: E402

FFMPEG = "ffmpeg"
FFMPEG_TIMEOUT_SEC = 120.0
MAX_FFMPEG_OUTPUT_BYTES = 256 * 1024 * 1024
MAX_FFMPEG_ERROR_BYTES = 64 * 1024
IO_CHUNK_BYTES = 64 * 1024
SR = 16000
WIN = 5.0
HOP = 2.5
W = int(WIN * SR)
H = int(HOP * SR)


class DecodeError(RuntimeError):
    """FFmpeg 启动、执行、超时、输出或音频长度错误。"""


# ── 音频 → 逐窗 RMS → dB ───────────────────────────────────────────────
def decode_db(path):
    """有界流式解码为 16k mono float，并按 5s 窗/2.5s hop 计算 dB。"""
    command = [
        FFMPEG, "-v", "error", "-i", path,
        "-f", "f32le", "-ac", "1", "-ar", str(SR), "-",
    ]
    try:
        process = subprocess.Popen(
            command,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            bufsize=0,
        )
    except OSError as exc:
        raise DecodeError("无法启动 FFmpeg: %s" % exc) from exc

    deadline = time.monotonic() + FFMPEG_TIMEOUT_SEC
    output = bytearray()
    error_tail = bytearray()
    selector = selectors.DefaultSelector()
    selector.register(process.stdout, selectors.EVENT_READ, "output")
    selector.register(process.stderr, selectors.EVENT_READ, "error")
    try:
        while selector.get_map():
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                raise DecodeError("FFmpeg 执行超过 %.1f 秒超时" % FFMPEG_TIMEOUT_SEC)
            events = selector.select(timeout=remaining)
            if not events:
                continue
            for key, _ in events:
                chunk = os.read(key.fileobj.fileno(), IO_CHUNK_BYTES)
                if not chunk:
                    selector.unregister(key.fileobj)
                    continue
                if key.data == "output":
                    if len(output) + len(chunk) > MAX_FFMPEG_OUTPUT_BYTES:
                        raise DecodeError(
                            "FFmpeg 输出超过 %d 字节上限" % MAX_FFMPEG_OUTPUT_BYTES
                        )
                    output.extend(chunk)
                else:
                    error_tail.extend(chunk)
                    if len(error_tail) > MAX_FFMPEG_ERROR_BYTES:
                        del error_tail[:-MAX_FFMPEG_ERROR_BYTES]
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            raise DecodeError("FFmpeg 执行超过 %.1f 秒超时" % FFMPEG_TIMEOUT_SEC)
        try:
            returncode = process.wait(timeout=remaining)
        except subprocess.TimeoutExpired as exc:
            raise DecodeError(
                "FFmpeg 执行超过 %.1f 秒超时" % FFMPEG_TIMEOUT_SEC
            ) from exc
        if returncode != 0:
            reason = error_tail.decode("utf-8", errors="replace").strip()
            raise DecodeError(
                "FFmpeg 退出码 %d%s"
                % (returncode, ": " + reason if reason else "（无错误输出）")
            )
        if not output:
            raise DecodeError("FFmpeg 成功退出但没有音频输出")
        if len(output) % np.dtype(np.float32).itemsize:
            raise DecodeError("FFmpeg float32 输出字节数不完整")
    finally:
        if process.poll() is None:
            process.kill()
        process.wait()
        selector.close()
        process.stdout.close()
        process.stderr.close()

    samples = np.frombuffer(output, dtype=np.float32)
    if samples.size < W:
        raise DecodeError(
            "解码音频不足一个窗口：%d/%d 样本" % (samples.size, W)
        )
    starts = np.arange(0, samples.size - W + 1, H)
    result = np.empty(len(starts), dtype=np.float64)
    for index, start in enumerate(starts):
        segment = samples[start:start + W].astype(np.float64)
        result[index] = np.sqrt((segment * segment).mean())
    return 20.0 * np.log10(result + 1e-6)


def map_db_to_arousal(db, floor, ceil):
    """dB → [-1,1] 的绝对响度映射（方案 A）。"""
    a = (db - floor) / (ceil - floor) * 2.0 - 1.0
    return np.clip(a, -1.0, 1.0)


# ── 投票（与 emotion_diag 一致，向量化）────────────────────────────────
def window_groups(v, a):
    """逐窗最近 auto 组下标（-1 = 近零弃权窗）。"""
    keep = ~((np.abs(v) < LOW_CONF) & (np.abs(a) < LOW_CONF))
    g = np.full(len(v), -1, dtype=np.int16)
    if keep.any():
        d = ((AUTO_ANCHOR[:, 0][None, :] - v[keep, None]) ** 2 +
             (AUTO_ANCHOR[:, 1][None, :] - a[keep, None]) ** 2)
        g[keep] = AUTO_IDX[d.argmin(axis=1)]
    return g


def _anchor_arrays(anchors):
    """返回 (av, aa, order)：order 把 auto 组下标映射到 GROUPS 下标。"""
    if anchors is not None:
        av = np.array([x[0] for x in anchors])
        aa = np.array([x[1] for x in anchors])
        order = [GROUPS.index(g) for g in AUTO]
    else:
        av, aa = AUTO_ANCHOR[:, 0], AUTO_ANCHOR[:, 1]
        order = list(AUTO_IDX)
    return av, aa, order


def group_hist(v, a, anchors=None):
    """给定锚点，统计逐窗落点分布。anchors 为 None 用默认锚点。"""
    av, aa, order = _anchor_arrays(anchors)
    keep = ~((np.abs(v) < LOW_CONF) & (np.abs(a) < LOW_CONF))
    cnt = np.zeros(len(GROUPS))
    if keep.any():
        d = ((av[None, :] - v[keep, None]) ** 2 + (aa[None, :] - a[keep, None]) ** 2)
        cnt[order] += np.bincount(d.argmin(axis=1), minlength=len(av))
    return cnt


def tags_of(v, a, anchors=None):
    """一首歌的展示词条（headline 列表）。"""
    av, aa, order = _anchor_arrays(anchors)
    keep = ~((np.abs(v) < LOW_CONF) & (np.abs(a) < LOW_CONF))
    if not keep.any():
        return []
    d = ((av[None, :] - v[keep, None]) ** 2 + (aa[None, :] - a[keep, None]) ** 2)
    win = d.argmin(axis=1)
    total = len(win)
    counts = np.bincount(win, minlength=len(av)).astype(np.float64)
    ratios = counts / total
    picked = []
    for gi in sorted_group_order(ratios, order):
        if ratios[gi] < MIN_RATIO:
            break
        picked.append(int(gi))
        if len(picked) >= MAX_TAGS:
            break
    return [HEADLINES[order[i]] for i in picked]


MIN_SPACING = 0.25   # 组间最小间距（低于此值两个词条无法区分）
ANCHOR_BOUND = 0.95  # 锚点绝对值上限（越界=模型够不到）
MAX_SHIFT = 0.40     # 锚点相对原语义位置的最大位移（超出则该组保持原锚点）


def _match_clusters(centers, max_shift=None, undo=None):
    """簇心 ↔ 组 1-1 贪心匹配。

    max_shift: 允许的**语义漂移**上限；超过则该簇不参与匹配（该组保持原锚点）。
    undo: 把（已标定的）簇心还原到标定前坐标系的仿射变换 v0 = v*S + B。
          位移约束必须在**标定前**比较——否则 B 的全局平移会被误算成语义漂移，
          约束形同虚设、锚点重标定退化成 no-op。
    """
    pairs = []
    for j, c in enumerate(centers):
        c0 = undo(c) if undo is not None else c
        for gi in AUTO_IDX:
            d = float(np.hypot(c0[0] - GROUPS[gi][1], c0[1] - GROUPS[gi][2]))
            if max_shift is not None and d > max_shift:
                continue
            pairs.append((d, j, int(gi)))
    pairs.sort()
    used_c, used_g, match = set(), set(), {}
    for _, j, gi in pairs:
        if j in used_c or gi in used_g:
            continue
        used_c.add(j)
        used_g.add(gi)
        match[gi] = j
    return match


def enforce_constraints(anchors, min_spacing=MIN_SPACING, bound=ANCHOR_BOUND):
    """施加硬约束：锚点落在 [-bound, bound]，组间最小间距 >= min_spacing。"""
    pts = np.array(anchors, dtype=np.float64).copy()
    pts = np.clip(pts, -bound, bound)
    for _ in range(300):
        moved = False
        for i in range(len(pts)):
            for j in range(i + 1, len(pts)):
                d = pts[j] - pts[i]
                dist = float(np.linalg.norm(d))
                if dist < min_spacing:
                    if dist < 1e-6:
                        d = np.array([1.0, 0.0])
                        dist = 1.0
                    push = (min_spacing - dist) / 2.0 * (d / dist)
                    pts[i] -= push
                    pts[j] += push
                    moved = True
        pts = np.clip(pts, -bound, bound)
        if not moved:
            break
    return [(float(p[0]), float(p[1])) for p in pts]


def data_centers(v, a):
    """输出分布自身的 9 个簇中心（与组 1-1 匹配）——锚点"应该"在哪。"""
    keep = ~((np.abs(v) < LOW_CONF) & (np.abs(a) < LOW_CONF))
    if keep.sum() < 50:
        return None
    pts = np.column_stack([v[keep], a[keep]])
    centers, _ = kmeans(pts, len(AUTO), seed=7)
    pairs = []
    for j, c in enumerate(centers):
        for gi in AUTO_IDX:
            pairs.append((float(np.hypot(c[0] - GROUPS[gi][1], c[1] - GROUPS[gi][2])), j, int(gi)))
    pairs.sort()
    used_c, used_g, match = set(), set(), {}
    for _, j, gi in pairs:
        if j in used_c or gi in used_g:
            continue
        used_c.add(j)
        used_g.add(gi)
        match[gi] = j
        if len(match) == len(AUTO):
            break
    return [(float(centers[match[gi]][0]), float(centers[match[gi]][1])) for gi in AUTO_IDX]


def recalibrate_anchors(v, a, iters=3, max_shift=MAX_SHIFT, undo=None):
    """方案 C：在输出分布上 k-means + 1-1 匹配 + 硬约束 + 位移约束。

    位移约束是关键：簇心必须离该组的**原语义锚点**足够近，否则该组保持原锚点。
    语料里若根本不存在「高 V + 低 A」这种组合（本库就是这样：安静的歌都偏伤感），
    无约束匹配会把「治愈」这类词条配到高能量簇上——语义直接崩坏。
    undo: 标定前坐标系的还原变换（见 _match_clusters）。
    """
    orig = [(g[1], g[2]) for g in AUTO]
    cur = list(orig)
    for _ in range(iters):
        keep = ~((np.abs(v) < LOW_CONF) & (np.abs(a) < LOW_CONF))
        if keep.sum() < 50:
            break
        pts = np.column_stack([v[keep], a[keep]])
        centers, _ = kmeans(pts, len(AUTO), seed=7)
        match = _match_clusters(centers, max_shift, undo)
        if not match:
            break
        cur = [orig[k] if gi not in match
               else (float(centers[match[gi]][0]), float(centers[match[gi]][1]))
               for k, gi in enumerate(AUTO_IDX)]
    return enforce_constraints(cur)


def half_split_agreement(songs, anchors):
    """前半/后半 top1 一致率；没有可配对半曲时返回 None。"""
    agree = []
    for song in songs:
        values, arousal = song["v"], song["a"]
        if len(values) != len(arousal):
            raise ValueError("逐窗 v/a 长度必须一致")
        if len(values) < 2:
            continue
        middle = len(values) // 2
        first = tags_of(values[:middle], arousal[:middle], anchors)
        second = tags_of(values[middle:], arousal[middle:], anchors)
        agree.append(1.0 if (first and second and first[0] == second[0]) else 0.0)
    return float(np.mean(agree)) * 100 if agree else None


def anchor_offsets(anchors, centers):
    """锚点与数据簇心偏移；簇心不可计算时逐项返回 None。"""
    if centers is None:
        return [None] * len(anchors)
    if len(anchors) != len(centers):
        raise ValueError("锚点与簇心数量必须一致")
    return [
        float(np.hypot(anchors[k][0] - centers[k][0], anchors[k][1] - centers[k][1]))
        for k in range(len(anchors))
    ]


def min_spacing_of(anchors):
    if len(anchors) < 2:
        return None
    distances = [
        float(np.hypot(anchors[i][0] - anchors[j][0], anchors[i][1] - anchors[j][1]))
        for i in range(len(anchors))
        for j in range(i + 1, len(anchors))
    ]
    minimum = min(distances)
    return minimum if math.isfinite(minimum) else None


def bootstrap_stability(songs, anchors, B=120, seed=7):
    """对窗口有放回重采样；无有效样本返回 None。"""
    if B <= 0:
        raise ValueError("Bootstrap 次数必须为正")
    rng = np.random.default_rng(seed)
    av, aa, order = _anchor_arrays(anchors)
    stable = []
    for song in songs:
        values, arousal = song["v"], song["a"]
        if len(values) != len(arousal):
            raise ValueError("逐窗 v/a 长度必须一致")
        count = len(values)
        if count == 0:
            continue
        base = tags_of(values, arousal, anchors)
        if not base:
            continue
        keep = ~((np.abs(values) < LOW_CONF) & (np.abs(arousal) < LOW_CONF))
        groups = np.full(count, -1, dtype=np.int16)
        one_hot = np.zeros((count, len(GROUPS)))
        if keep.any():
            distance = (
                (av[None, :] - values[keep, None]) ** 2
                + (aa[None, :] - arousal[keep, None]) ** 2
            )
            groups[keep] = distance.argmin(axis=1)
        for index in range(count):
            if groups[index] >= 0:
                one_hot[index, order[groups[index]]] = 1.0
        indices = rng.integers(0, count, size=(B, count))
        counts = one_hot[indices].sum(axis=1)
        totals = counts.sum(axis=1, keepdims=True)
        with np.errstate(invalid="ignore", divide="ignore"):
            ratios = np.where(totals > 0, counts / np.maximum(totals, 1), 0.0)
        hit = 0
        for batch in range(B):
            ratio = ratios[batch]
            picked = []
            for group_index in sorted_group_order(ratio):
                if ratio[group_index] < MIN_RATIO:
                    break
                picked.append(int(group_index))
                if len(picked) >= MAX_TAGS:
                    break
            if picked and HEADLINES[picked[0]] == base[0]:
                hit += 1
        stable.append(hit / B)
    return float(np.mean(stable)) if stable else None


def artist_icc(song_ids, artists, values):
    """艺人级 ICC；单艺人、常量或自由度不足时返回 None。"""
    if not (len(song_ids) == len(artists) == len(values)):
        raise ValueError("ICC 的 song/artist/value 长度必须一致")
    groups = collections.defaultdict(list)
    for _, artist, value in zip(song_ids, artists, values):
        number = float(value)
        if not math.isfinite(number):
            raise ValueError("ICC 输入必须是有限数值")
        groups[artist].append(number)
    samples = [np.asarray(group, dtype=np.float64) for group in groups.values() if len(group) >= 2]
    if len(samples) < 2:
        return None
    all_values = np.concatenate(samples)
    grand, n, k = all_values.mean(), len(all_values), len(samples)
    if n <= k:
        return None
    ssb = sum(len(group) * (group.mean() - grand) ** 2 for group in samples)
    ssw = sum(((group - group.mean()) ** 2).sum() for group in samples)
    dfb, dfw = k - 1, n - k
    msb, msw = ssb / dfb, ssw / dfw
    n0 = (n - sum(len(group) ** 2 for group in samples) / n) / dfw
    denominator = msb + (n0 - 1) * msw
    if not math.isfinite(denominator) or denominator <= 0.0:
        return None
    result = float((msb - msw) / denominator)
    return result if math.isfinite(result) else None


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--db", required=True)
    ap.add_argument("--audio", required=True)
    ap.add_argument("--out", default="")
    ap.add_argument("--best", default=None, help="要展开细节的方案名")
    ap.add_argument(
        "--full-library",
        action="store_true",
        help="无音频样本的歌也纳入；仅允许与 --only-no-a 组合",
    )
    ap.add_argument("--only-no-a", action="store_true", help="只跑不含 A 的方案")
    ap.add_argument(
        "--db-cache",
        default="",
        help="app 精确路径的 dB 缓存(JSON: {songId: [dB...]})，由 tools 侧生成",
    )
    args = ap.parse_args()
    if args.full_library and not args.only_no_a:
        ap.error("--full-library 只能与 --only-no-a 一起使用")
    if (
        args.only_no_a
        and args.best is not None
        and not (args.best == "现状" or args.best.startswith("不A"))
    ):
        ap.error("--best 指定的方案与 --only-no-a 不兼容")
    best_name = args.best or ("不A+B1+C" if args.only_no_a else "A7+B1+C")

    try:
        sys.stdout.reconfigure(encoding="utf-8")
    except Exception:
        pass

    try:
        con = connect_readonly(args.db)
    except (FileNotFoundError, sqlite3.Error) as exc:
        print(str(exc))
        return 1
    con.row_factory = sqlite3.Row

    db_cache = None
    if args.db_cache:
        try:
            with io.open(args.db_cache, "r", encoding="utf-8") as stream:
                raw_cache = json.load(stream)
            if not isinstance(raw_cache, dict):
                raise ValueError("缓存顶层必须是 songId → 数组的对象")
            db_cache = {}
            for song_id, values in raw_cache.items():
                array = np.asarray(values, dtype=np.float64)
                if array.ndim != 1 or not np.isfinite(array).all():
                    raise ValueError("song %s 的缓存必须是一维有限数值数组" % song_id)
                db_cache[str(song_id)] = array
        except (OSError, TypeError, ValueError) as exc:
            con.close()
            print("dB 缓存错误: %s" % exc)
            return 2
        print(f"载入 dB 缓存: {args.db_cache}（{len(db_cache)} 首，app 精确路径）")

    rows = con.execute("""
        SELECT e.songId, e.curveJson, e.valence, e.arousal, e.vocalScore, s.artist, s.title
        FROM song_emotions e JOIN songs s ON s.id = e.songId
        WHERE e.windowsAnalyzed > 0
    """).fetchall()
    meta = {r["songId"]: (r["artist"], r["title"]) for r in rows}

    # ── 载入音频样本并与库里的曲线配对 ──
    songs = []
    skipped = 0
    for sid, (artist, title) in meta.items():
        candidate = None
        for extension in ("flac", "mp3", "m4a", "wav"):
            path = os.path.join(args.audio, f"{sid}.{extension}")
            if os.path.exists(path):
                candidate = path
                break
        cached = db_cache.get(str(sid)) if db_cache is not None else None
        if candidate is None and not args.full_library and cached is None:
            continue
        row = next(item for item in rows if item["songId"] == sid)
        try:
            pairs = parse_curve_json(row["curveJson"])
        except (TypeError, ValueError) as exc:
            print(f"跳过歌曲 {sid}：曲线错误：{exc}")
            skipped += 1
            continue
        if not pairs:
            skipped += 1
            continue
        raw_curve = np.asarray(pairs, dtype=np.float64).reshape(-1, 2)
        # 库存曲线只在入口补偿一次，后续仿真、投票与锚点计算共享该派生结果。
        curve = adjusted_curve(raw_curve, row["vocalScore"])
        values = curve[:, 0]
        arousal = curve[:, 1]
        if candidate is None and cached is not None:
            matched = min(len(cached), len(values))
            if matched < 4:
                skipped += 1
                continue
            songs.append({
                "id": sid, "artist": artist, "title": title,
                "v": values[:matched], "a": arousal[:matched], "db": cached[:matched],
            })
            continue
        if candidate is None:
            # --full-library 与 --only-no-a 组合时，仅用模型自身 arousal 做 B/C 分析。
            songs.append({
                "id": sid, "artist": artist, "title": title,
                "v": values, "a": arousal, "db": None,
            })
            continue
        if cached is not None:
            decibels = cached
        else:
            try:
                decibels = decode_db(candidate)
            except DecodeError as exc:
                print(f"跳过歌曲 {sid}：{exc}")
                skipped += 1
                continue
        matched = min(len(decibels), len(values))
        if matched < 4:
            skipped += 1
            continue
        songs.append({
            "id": sid, "artist": artist, "title": title,
            "v": values[:matched], "a": arousal[:matched], "db": decibels[:matched],
        })

    print("=" * 78)
    print("  情绪 V/A 改造离线模拟")
    print("=" * 78)
    print(f"音频样本: {len(songs)} 首（跳过 {skipped}）")
    print("曲线口径: 库存原始曲线 + v5 读时人声补偿（仅一次）")
    if not songs:
        print("没有可用样本。")
        con.close()
        return 1

    dbs = [song["db"] for song in songs if song["db"] is not None]
    all_db = np.concatenate(dbs) if dbs else None
    if all_db is None:
        print("真实 dB 分布: 不可计算（无音频或 dB 缓存）")
    else:
        print(
            f"真实 dB 分布: min={all_db.min():.1f} p5={np.percentile(all_db, 5):.1f} "
            f"median={np.median(all_db):.1f} p95={np.percentile(all_db, 95):.1f} "
            f"max={all_db.max():.1f}"
        )

    # ── 方案矩阵 ──
    A_CANDS = {
        "A1 (-60..0dB)": (-60.0, 0.0),
        "A2 (-45..0dB)": (-45.0, 0.0),
        "A3 (-40..-5dB)": (-40.0, -5.0),
        "A5 (-35..-5dB)": (-35.0, -5.0),
        "A6 (-40..0dB)": (-40.0, 0.0),
        "A7 (-30..-5dB)": (-30.0, -5.0),
    }
    if all_db is not None:
        A_CANDS["A4 (自适应 p5..p95)"] = (
            float(np.percentile(all_db, 5)),
            float(np.percentile(all_db, 95)),
        )
    B_CANDS = {
        "B1 (0.25,0.85)": (0.25, 0.85),
        "B2 (0.25,1.00)": (0.25, 1.00),
        "B3 (0.30,0.70)": (0.30, 0.70),
        "B4 (0.00,1.00)": (0.00, 1.00),
    }

    def evaluate(a_name, b_name, do_c, shift=MAX_SHIFT):
        """返回一组方案的指标。"""
        if a_name is None:
            per_song_a = {song["id"]: song["a"] for song in songs}
        else:
            floor, ceil = A_CANDS[a_name]
            if any(song["db"] is None for song in songs):
                raise ValueError("方案 A 需要每首样本都有音频或 dB 缓存")
            per_song_a = {
                song["id"]: map_db_to_arousal(song["db"], floor, ceil)
                for song in songs
            }
        if b_name is None:
            B, S = 0.0, 1.0
            per_song_v = {s["id"]: s["v"] for s in songs}
        else:
            B, S = B_CANDS[b_name]
            # 与 EmotionAnalyzer.calibrateValence 一致: 标定后 clamp 回 [-1,1]
            per_song_v = {
                s["id"]: np.clip((s["v"] - B) / S, -1.0, 1.0) for s in songs
            }

        allv = np.concatenate([per_song_v[s["id"]] for s in songs])
        alla = np.concatenate([per_song_a[s["id"]] for s in songs])

        if do_c:
            # 位移约束在"标定前"坐标系里比较: undo 把标定后的簇心还原回去
            undo = (lambda c: (c[0] * S + B, c[1])) if b_name is not None else None
            anchors = recalibrate_anchors(allv, alla, max_shift=shift, undo=undo)
        else:
            anchors = enforce_constraints([(g[1], g[2]) for g in AUTO])

        hist = group_hist(allv, alla, anchors)
        hist_n = hist / max(hist.sum(), 1)
        # 负面组（anchorV<0）窗占比
        neg = sum(hist_n[i] for i, gi in enumerate(AUTO_IDX) if GROUPS[gi][1] < 0)
        # 极差：各 auto 组占比 max/min（>0 的组）
        auto_h = np.array([hist_n[index] for index in AUTO_IDX])
        nonzero = auto_h[auto_h > 0]
        spread = float(auto_h.max() / nonzero.min()) if nonzero.size else None
        centers = data_centers(allv, alla)
        offsets = anchor_offsets(anchors, centers)
        valid_offsets = [offset for offset in offsets if offset is not None]
        offset_max = float(max(valid_offsets)) if valid_offsets else None

        top1 = []
        for song in songs:
            tags = tags_of(
                per_song_v[song["id"]], per_song_a[song["id"]], anchors
            )
            top1.append(tags[0] if tags else None)
        counter = collections.Counter(tag for tag in top1 if tag)
        song_count = len(songs)
        cold = min(counter.values()) if counter else 0

        sim_songs = [
            {"v": per_song_v[song["id"]], "a": per_song_a[song["id"]]}
            for song in songs
        ]
        stability = bootstrap_stability(sim_songs, anchors)
        half = half_split_agreement(sim_songs, anchors)
        icc_v = artist_icc(
            [song["id"] for song in songs],
            [song["artist"] for song in songs],
            [float(per_song_v[song["id"]].mean()) for song in songs],
        )
        icc_a = artist_icc(
            [song["id"] for song in songs],
            [song["artist"] for song in songs],
            [float(per_song_a[song["id"]].mean()) for song in songs],
        )

        return {
            "a": a_name or "现状",
            "b": b_name or "不标定",
            "c": "重标定" if do_c else "不重标定",
            "燃可达%": float((alla >= 0.6).mean() * 100),
            "低能可达%": float((alla <= -0.5).mean() * 100),
            "V均值": float(allv.mean()),
            "负面组%": float(neg * 100),
            "偏移max": offset_max,
            "词条极差": spread,
            "冷门词条": cold,
            "最小间距": min_spacing_of(anchors),
            "稳定率%": stability * 100 if stability is not None else None,
            "半曲一致%": half,
            "ICC_V": icc_v,
            "ICC_A": icc_a,
            "anchors": anchors,
            "top1": counter,
            "n": song_count,
        }

    print("\n" + "=" * 78)
    print("  方案矩阵（判据见 docs/architecture/EMOTION_VA_UPGRADE.md §2）")
    print("=" * 78)
    hdr = ["方案", "燃可达%", "低能可达%", "V均值", "负面组%", "偏移max", "词条极差", "冷门词条", "最小间距", "稳定率%", "半曲一致%", "ICC_V"]
    rows_out = []
    combos = [
        ("现状", None, None, False),
        ("不A+B1+C", None, "B1 (0.25,0.85)", True),
        ("不A+B1+不C", None, "B1 (0.25,0.85)", False),
        ("不A+不B+C", None, None, True),
        ("不A+B2+C", None, "B2 (0.25,1.00)", True),
        ("不A+B3+C", None, "B3 (0.30,0.70)", True),
        ("不A+B4+C", None, "B4 (0.00,1.00)", True),
        ("不A+不B+C(约束0.40)", None, None, True, 0.40),
        ("不A+不B+C(约束0.60)", None, None, True, 0.60),
        ("不A+不B+C(约束0.80)", None, None, True, 0.80),
        ("不A+不B+C(约束1.20)", None, None, True, 1.20),
        ("A1+B1+C", "A1 (-60..0dB)", "B1 (0.25,0.85)", True),
        ("A1+B1 (不C)", "A1 (-60..0dB)", "B1 (0.25,0.85)", False),
        ("A1+不B+C", "A1 (-60..0dB)", None, True),
        ("A1+不B+不C", "A1 (-60..0dB)", None, False),
        ("A2+B1+C", "A2 (-45..0dB)", "B1 (0.25,0.85)", True),
        ("A3+B1+C", "A3 (-40..-5dB)", "B1 (0.25,0.85)", True),
        ("A4+B1+C", "A4 (自适应 p5..p95)", "B1 (0.25,0.85)", True),
        ("A5+B1+C", "A5 (-35..-5dB)", "B1 (0.25,0.85)", True),
        ("A6+B1+C", "A6 (-40..0dB)", "B1 (0.25,0.85)", True),
        ("A7+B1+C", "A7 (-30..-5dB)", "B1 (0.25,0.85)", True),
        ("A3+B2+C", "A3 (-40..-5dB)", "B2 (0.25,1.00)", True),
        ("A7+B1+C(无位移约束)", "A7 (-30..-5dB)", "B1 (0.25,0.85)", True, None),
        ("A7+B1+C(约束0.60)", "A7 (-30..-5dB)", "B1 (0.25,0.85)", True, 0.60),
        ("A7+B1+C(约束0.25)", "A7 (-30..-5dB)", "B1 (0.25,0.85)", True, 0.25),
        ("A4+B1+C(约束0.25)", "A4 (自适应 p5..p95)", "B1 (0.25,0.85)", True, 0.25),
        ("A7+不B+C", "A7 (-30..-5dB)", None, True),
        ("A7+不B+不C", "A7 (-30..-5dB)", None, False),
        ("A7+B1+不C", "A7 (-30..-5dB)", "B1 (0.25,0.85)", False),
        ("A1+B2+C", "A1 (-60..0dB)", "B2 (0.25,1.00)", True),
        ("A1+B3+C", "A1 (-60..0dB)", "B3 (0.30,0.70)", True),
        ("A1+B4+C", "A1 (-60..0dB)", "B4 (0.00,1.00)", True),
    ]
    print(f"  {'方案':<16}" + "".join(f"{h:>11}" for h in hdr[1:]))
    for item in combos:
        name, a_name, b_name, do_c = item[:4]
        if args.only_no_a and a_name is not None:
            continue
        if a_name is not None and a_name not in A_CANDS:
            continue
        shift = item[4] if len(item) > 4 else MAX_SHIFT
        result = evaluate(a_name, b_name, do_c, shift)
        result["name"] = name
        rows_out.append(result)
        print(
            f"  {name:<16}"
            + "".join(
                f"{format_optional(result[column], '.3f'):>11}"
                for column in hdr[1:]
            )
        )

    # 详细：推荐方案
    selected = [result for result in rows_out if result["name"] == best_name]
    if not selected:
        con.close()
        print(f"方案 {best_name} 不在当前参数组合中")
        return 2
    rec = selected[0]
    print("\n" + "=" * 78)
    print(f"  方案 {best_name} 详情")
    print("=" * 78)
    print("  新锚点表（auto 组，按匹配顺序）:")
    for index, group_index in enumerate(AUTO_IDX):
        group = GROUPS[group_index]
        print(
            f"    {group[3]:<6} ({group[1]:+.2f},{group[2]:+.2f})  →  "
            f"({rec['anchors'][index][0]:+.3f},{rec['anchors'][index][1]:+.3f})"
        )
    print("\n  top1 词条分布（每首歌的首个词条）:")
    for word, count in rec["top1"].most_common():
        print(f"    {word:<6} {count:>4} 首 ({count / rec['n'] * 100:5.1f}%)")
    print(
        "\n  ICC_V=%s  ICC_A=%s"
        % (format_optional(rec["ICC_V"]), format_optional(rec["ICC_A"]))
    )
    print("  注: 样本内每艺人仅 1-2 首，ICC_V 严重低估，不可与全库 0.661 直接比较；")
    print("      ICC_A(RMS 响度) 有比较意义 —— 上升=模型在加强『认人』")

    con.close()
    if args.out:
        with io.open(args.out, "w", encoding="utf-8") as stream:
            stream.write("# 情绪 V/A 改造离线模拟结果\n\n")
            stream.write(f"样本: {len(songs)} 首（可用样本）\n\n")
            stream.write("| " + " | ".join(hdr) + " |\n")
            stream.write("|" + "---|" * len(hdr) + "\n")
            for result in rows_out:
                values = [format_optional(result[column], ".3f") for column in hdr[1:]]
                stream.write("| " + " | ".join([result["name"], *values]) + " |\n")
            stream.write(f"\n## 推荐方案 {best_name} 的新锚点\n\n")
            stream.write("| 组 | 当前锚点 | 新锚点 |\n|---|---|---|\n")
            for index, group_index in enumerate(AUTO_IDX):
                group = GROUPS[group_index]
                stream.write(
                    f"| {group[3]} | ({group[1]:+.2f}, {group[2]:+.2f}) | "
                    f"({rec['anchors'][index][0]:+.3f}, "
                    f"{rec['anchors'][index][1]:+.3f}) |\n"
                )
        print(f"\n  已写出: {args.out}")

    return 0


if __name__ == "__main__":
    sys.exit(main())
