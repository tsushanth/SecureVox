"""Accuracy of the background-mode decoder choices, measured with whisper.cpp v1.7.2 on a Mac (CPU only, no Accelerate/BLAS/Metal).

What it compares (the three things the background mode changes without a measurement behind them):
  retries   temperature fallback on vs off (whisper.cpp `-nf`), the setting "Retry unclear parts"
  chunks    30 s vs 15 s chunks with 1 s overlap, cut and stitched the way TranscriptionWorker does it
  kernel    the baseline build (-march=armv8-a+fp+simd, fp32 accumulation) vs the dot-product build
            (-march=armv8.2-a+fp16+dotprod, fp16 vector arithmetic: FP16_VA=1), the two native copies the app ships

Needs (paths by environment variable, nothing is downloaded here):
  WCPP_BASE, WCPP_DOT   the `main` executables of the two builds (see README section "Background decoding")
  MODELS_DIR            ggml-tiny.bin, ggml-base.bin, ggml-small.bin (stock f16) and the Collabora Hindi q5_1 files
  SETS_JSON             {"hi": [{"wav","ref","dur"}...], "en": [...]}   (Mozilla Common Voice 17.0 test clips, CC0)
  OUT_DIR               where results (jsonl cache, results.json) are written; reruns resume from the cache
Usage: python3 -I background_decoding.py retries|kernel|chunks|report
"""
import json, os, re, resource, subprocess, sys, unicodedata, wave
import numpy as np

E = os.environ
MAIN = {"base": E.get("WCPP_BASE", ""), "dot": E.get("WCPP_DOT", "")}
MD = E.get("MODELS_DIR", "models")
MODELS = {
    "tiny": f"{MD}/ggml-tiny.bin", "base": f"{MD}/ggml-base.bin", "small": f"{MD}/ggml-small.bin",
    "hi-tiny-q5": f"{MD}/collabora-tiny-hi-q5_1.bin", "hi-base-q5": f"{MD}/collabora-base-hi-q5_1.bin",
}
LIMIT = {"small": 12}  # the 488 MB f16 model is slow without Accelerate: fewer clips
OUT = E.get("OUT_DIR", "out")
os.makedirs(OUT, exist_ok=True)
CACHE = f"{OUT}/cache.jsonl"
TS = re.compile(r"^\[(\d\d):(\d\d):(\d\d)\.(\d{3}) --> (\d\d):(\d\d):(\d\d)\.(\d{3})\]\s?(.*)$")
FALL = re.compile(r"fallbacks =\s*(\d+) p /\s*(\d+) h")


def norm(s):
    """Same normaliser as the Hindi evaluation (hindi-eval/scripts/scorelib.py): NFC, no zero-width marks, punctuation to space."""
    s = unicodedata.normalize("NFC", s).lower()
    s = re.sub("[​‌‍­﻿]", "", s)
    s = "".join(" " if (unicodedata.category(c)[0] in "PS" or c in "।॥") else c for c in s)
    return " ".join(s.split())


def edits(a, b):
    """Levenshtein distance between two sequences."""
    prev = list(range(len(b) + 1))
    for i, x in enumerate(a, 1):
        cur = [i]
        for j, y in enumerate(b, 1):
            cur.append(min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + (x != y)))
        prev = cur
    return prev[-1]


def wer_counts(ref, hyp):
    r, h = norm(ref).split(), norm(hyp).split()
    return edits(r, h), max(1, len(r))


def has_loop(h):
    w = norm(h).split()
    g = {}
    for i in range(len(w) - 3):
        k = tuple(w[i:i + 4]); g[k] = g.get(k, 0) + 1
    return any(v >= 3 for v in g.values())


def run_main(build, model, wav, lang, nf, threads=4, extra=()):
    cmd = [MAIN[build], "-m", MODELS[model], "-f", wav, "-l", lang, "-t", str(threads), "-bs", "1"]  # the app: greedy
    if nf:
        cmd.append("-nf")
    cmd += list(extra)
    c0 = resource.getrusage(resource.RUSAGE_CHILDREN)
    p = subprocess.run(cmd, capture_output=True)
    c1 = resource.getrusage(resource.RUSAGE_CHILDREN)
    cpu = (c1.ru_utime - c0.ru_utime) + (c1.ru_stime - c0.ru_stime)
    out, err = p.stdout.decode("utf-8", "replace"), p.stderr.decode("utf-8", "replace")
    segs = []
    for line in out.splitlines():
        m = TS.match(line)
        if m:
            g = m.groups()
            segs.append((int(g[0]) * 3600000 + int(g[1]) * 60000 + int(g[2]) * 1000 + int(g[3]), g[8].strip()))
    f = FALL.search(err)
    return {"segs": segs, "hyp": " ".join(t for _, t in segs), "fallbacks": int(f.group(1)) if f else 0, "cpu": round(cpu, 3)}


def cached(key, fn):
    if not hasattr(cached, "db"):
        cached.db = {}
        if os.path.exists(CACHE):
            for line in open(CACHE, encoding="utf-8"):
                r = json.loads(line); cached.db[r["key"]] = r["val"]
    if key not in cached.db:
        val = fn()
        cached.db[key] = val
        with open(CACHE, "a", encoding="utf-8") as fh:
            fh.write(json.dumps({"key": key, "val": val}, ensure_ascii=False) + "\n")
    return cached.db[key]


def clips(lang):
    if lang.endswith("_noisy"):
        return noisy_clips(lang[:-6])
    return json.load(open(E["SETS_JSON"], encoding="utf-8"))[lang][:-1]  # the last clip of a partial download may be cut


def noisy_clips(lang, snr_db=10.0, n=40):
    """The first [n] clips with white noise added at [snr_db] dB (fixed seed): the hard audio where decoder retries matter."""
    d = f"{OUT}/noisy_{lang}"
    os.makedirs(d, exist_ok=True)
    rng = np.random.default_rng(1)
    out = []
    for i, it in enumerate(clips(lang)[:n]):
        path = f"{d}/{i:03d}.wav"
        with wave.open(it["wav"], "rb") as w:
            x = np.frombuffer(w.readframes(w.getnframes()), dtype=np.int16).astype(np.float64)
        noise = rng.standard_normal(len(x))
        gain = np.sqrt((x ** 2).mean() / (10 ** (snr_db / 10)) / max(1e-9, (noise ** 2).mean()))
        y = np.clip(x + noise * gain, -32768, 32767).astype(np.int16)
        with wave.open(path, "wb") as w:
            w.setnchannels(1); w.setsampwidth(2); w.setframerate(16000); w.writeframes(y.tobytes())
        out.append({"wav": path, "ref": it["ref"], "dur": it["dur"]})
    return out


def run_batch(build, model, wavs, lang, nf, tag, threads=4):
    """Several files in one whisper.cpp process (the model is loaded once): the text of file i goes to its own -of prefix."""
    d = f"{OUT}/_batch_{tag}"
    os.makedirs(d, exist_ok=True)
    cmd = [MAIN[build], "-m", MODELS[model], "-l", lang.split("_")[0], "-t", str(threads), "-bs", "1", "-otxt"]  # the app: greedy
    if nf:
        cmd.append("-nf")
    for i, w in enumerate(wavs):
        cmd += ["-f", w, "-of", f"{d}/{i}"]
    p = subprocess.run(cmd, capture_output=True)
    f = FALL.search(p.stderr.decode("utf-8", "replace"))
    hyps = []
    for i in range(len(wavs)):
        try:
            hyps.append(" ".join(open(f"{d}/{i}.txt", "rb").read().decode("utf-8", "replace").split()))
        except FileNotFoundError:
            hyps.append("")
    return {"hyps": hyps, "fallbacks": int(f.group(1)) if f else 0}


def per_clip(build, model, lang, nf, batch=25):
    items = clips(lang)[:LIMIT.get(model, int(E.get("MAX_CLIPS", "1000")))]
    rows = []
    for k in range(0, len(items), batch):
        part = items[k:k + batch]
        tag = f"{build}_{model}_{lang}_{int(nf)}_{k}"
        r = cached(f"batch|{tag}|{len(part)}", lambda: run_batch(build, model, [it["wav"] for it in part], lang, nf, tag))
        for j, (it, hyp) in enumerate(zip(part, r["hyps"])):
            e, n = wer_counts(it["ref"], hyp)
            rows.append({"e": e, "n": n, "loop": has_loop(hyp), "empty": not hyp.strip(), "fb": r["fallbacks"] if j == 0 else 0, "hyp": norm(hyp)})
    return rows


def long_files(lang, secs=60.0):
    """Joins the clips (0.3 s of silence between) into files of about [secs] with the joined reference text."""
    path = f"{OUT}/long_{lang}.json"
    if os.path.exists(path):
        return json.load(open(path, encoding="utf-8"))
    files, cur, refs, dur = [], [], [], 0.0
    gap = np.zeros(int(0.3 * 16000), dtype=np.int16)
    def flush():
        nonlocal cur, refs, dur
        if not cur:
            return
        p = f"{OUT}/long_{lang}_{len(files):02d}.wav"
        data = np.concatenate(cur)
        with wave.open(p, "wb") as w:
            w.setnchannels(1); w.setsampwidth(2); w.setframerate(16000); w.writeframes(data.tobytes())
        files.append({"wav": p, "ref": " ".join(refs), "dur": len(data) / 16000}); cur, refs, dur = [], [], 0.0
    for it in clips(lang):
        with wave.open(it["wav"], "rb") as w:
            x = np.frombuffer(w.readframes(w.getnframes()), dtype=np.int16)
        cur += [x, gap]; refs.append(it["ref"]); dur += len(x) / 16000 + 0.3
        if dur >= secs:
            flush()
    flush()
    json.dump(files, open(path, "w", encoding="utf-8"), ensure_ascii=False)
    return files


def chunked(build, model, lang, nf, item, chunk_s, extra=()):
    """TranscriptionWorker's loop: chunk k starts at k*N minus 1 s (k>0), ends N + 1 s later; segments that start inside the
    1 s overlap of a later chunk are dropped (ChunkTiming.isNewSegment)."""
    with wave.open(item["wav"], "rb") as w:
        x = np.frombuffer(w.readframes(w.getnframes()), dtype=np.int16)
    N, OV = int(chunk_s * 16000), 16000
    total = len(x); k = 0; text = []; fb = 0; cpu_total = [0.0]
    while True:
        start = max(0, k * N - (OV if k > 0 else 0))
        if start >= total or k * N >= total:
            break
        end = min(start + N + OV, total)
        tmp = f"{OUT}/_chunk.wav"
        with wave.open(tmp, "wb") as w:
            w.setnchannels(1); w.setsampwidth(2); w.setframerate(16000); w.writeframes(x[start:end].tobytes())
        key = f"chunk|{build}|{model}|{lang}|{int(nf)}|{chunk_s}|{item['wav']}|{k}" + (f"|{'_'.join(extra)}" if extra else "")
        r = cached(key, lambda: run_main(build, model, tmp, lang, nf, extra=extra))
        cpu_total[0] += r.get("cpu", 0.0)
        ov_ms = 1000 if k > 0 else 0
        text += [t for s, t in r["segs"] if s >= ov_ms]
        fb += r["fallbacks"]; k += 1
    return " ".join(text), fb, cpu_total[0]


def boot(num, den, B=2000, seed=0):
    rng = np.random.default_rng(seed); n = len(num); idx = rng.integers(0, n, (B, n))
    v = num[idx].sum(1) / den[idx].sum(1) * 100
    return num.sum() / den.sum() * 100, float(np.percentile(v, 2.5)), float(np.percentile(v, 97.5))


def boot_diff(n1, d1, n2, d2, B=2000, seed=0):
    rng = np.random.default_rng(seed); n = len(n1); idx = rng.integers(0, n, (B, n))
    v = (n1[idx].sum(1) / d1[idx].sum(1) - n2[idx].sum(1) / d2[idx].sum(1)) * 100
    return (n1.sum() / d1.sum() - n2.sum() / d2.sum()) * 100, float(np.percentile(v, 2.5)), float(np.percentile(v, 97.5))


def summarise(rows):
    num = np.array([r["e"] for r in rows], float); den = np.array([r["n"] for r in rows], float)
    return num, den, boot(num, den), sum(r["loop"] for r in rows), sum(r["empty"] for r in rows), sum(r["fb"] for r in rows)


PAIRS_RETRY = [("tiny", "en"), ("base", "en"), ("hi-tiny-q5", "hi"), ("hi-base-q5", "hi")]
PAIRS_RETRY_NOISY = [("tiny", "en_noisy"), ("base", "en_noisy"), ("hi-tiny-q5", "hi_noisy"), ("hi-base-q5", "hi_noisy")]
PAIRS_KERNEL = [("tiny", "en"), ("base", "en"), ("small", "en"), ("hi-tiny-q5", "hi"), ("hi-base-q5", "hi")]
PAIRS_CHUNK = [("hi-tiny-q5", "hi"), ("hi-base-q5", "hi"), ("tiny", "en"), ("base", "en")]


def main(what):
    res = json.load(open(f"{OUT}/results.json")) if os.path.exists(f"{OUT}/results.json") else {}
    if what in ("retries", "retries_noisy"):
        for model, lang in (PAIRS_RETRY if what == "retries" else PAIRS_RETRY_NOISY):
            on, off = per_clip("base", model, lang, False), per_clip("base", model, lang, True)
            a, b = summarise(on), summarise(off)
            res[f"retries|{model}|{lang}"] = {
                "n_clips": len(on), "on": {"wer": a[2], "loops": a[3], "empty": a[4], "fallbacks": a[5]},
                "off": {"wer": b[2], "loops": b[3], "empty": b[4], "fallbacks": b[5]},
                "off_minus_on": boot_diff(b[0], b[1], a[0], a[1]),
                "identical": sum(x["hyp"] == y["hyp"] for x, y in zip(on, off))}
            print("retries", model, lang, res[f"retries|{model}|{lang}"], flush=True)
    elif what == "capped":
        # Middle ground between retries on (up to 6 attempts, temperatures 0 to 1 in steps of 0.2) and off (1 attempt): at most 3
        # attempts (0, 0.4, 0.8), with CPU seconds so the cost can be compared.
        for model, lang in [("hi-tiny-q5", "hi"), ("hi-base-q5", "hi"), ("tiny", "en")]:
            files = long_files(lang)
            variants = {"30s_on": (30, False, ()), "30s_off": (30, True, ()), "30s_capped": (30, False, ("-tpi", "0.4")),
                        "15s_off": (15, True, ()), "15s_capped": (15, False, ("-tpi", "0.4")), "15s_on": (15, False, ())}
            out = {"n_files": len(files), "minutes": round(sum(f["dur"] for f in files) / 60, 1)}
            rows = {}
            for name, (cs, nf, extra) in variants.items():
                rr, cpu = [], 0.0
                for f in files:
                    hyp, fb, c = chunked("base", model, lang, nf, f, cs, extra=extra)
                    e, n = wer_counts(f["ref"], hyp); cpu += c
                    rr.append({"e": e, "n": n, "loop": has_loop(hyp), "empty": not hyp.strip(), "fb": fb, "hyp": hyp})
                rows[name] = rr
                sm = summarise(rr); out[name] = {"wer": sm[2], "loops": sm[3], "empty": sm[4], "fallbacks": sm[5], "cpu_s": round(cpu, 1)}
            ref = summarise(rows["30s_on"])
            for name in ("30s_off", "30s_capped", "15s_off", "15s_capped", "15s_on"):
                sm = summarise(rows[name]); out[f"{name}_minus_30s_on"] = boot_diff(sm[0], sm[1], ref[0], ref[1])
            res[f"capped|{model}|{lang}"] = out
            print("capped", model, lang, out, flush=True)
    elif what == "kernel":
        for model, lang in PAIRS_KERNEL:
            for nf in (True, False) if model in ("tiny", "hi-tiny-q5") else (True,):
                bb, dd = per_clip("base", model, lang, nf), per_clip("dot", model, lang, nf)
                a, b = summarise(bb), summarise(dd)
                res[f"kernel|{model}|{lang}|{'retries_off' if nf else 'retries_on'}"] = {
                    "n_clips": len(bb), "baseline": {"wer": a[2], "loops": a[3], "empty": a[4]}, "dotprod": {"wer": b[2], "loops": b[3], "empty": b[4]},
                    "dot_minus_base": boot_diff(b[0], b[1], a[0], a[1]), "identical": sum(x["hyp"] == y["hyp"] for x, y in zip(bb, dd))}
                print("kernel", model, lang, nf, res[f"kernel|{model}|{lang}|{'retries_off' if nf else 'retries_on'}"], flush=True)
    elif what == "chunks":
        for model, lang in PAIRS_CHUNK:
            files = long_files(lang)
            variants = {"30s_retries_on": (30, False), "30s_retries_off": (30, True), "15s_retries_off": (15, True)}
            rows = {}
            for name, (cs, nf) in variants.items():
                rr = []
                for f in files:
                    hyp, fb, _cpu = chunked("base", model, lang, nf, f, cs)
                    e, n = wer_counts(f["ref"], hyp)
                    rr.append({"e": e, "n": n, "loop": has_loop(hyp), "empty": not hyp.strip(), "fb": fb, "hyp": hyp})
                rows[name] = rr
            out = {"n_files": len(files), "minutes": round(sum(f["dur"] for f in files) / 60, 1)}
            for name, rr in rows.items():
                s = summarise(rr); out[name] = {"wer": s[2], "loops": s[3], "empty": s[4], "fallbacks": s[5]}
            ref = summarise(rows["30s_retries_on"]); 
            for name in ("30s_retries_off", "15s_retries_off"):
                s = summarise(rows[name]); out[f"{name}_minus_30s_retries_on"] = boot_diff(s[0], s[1], ref[0], ref[1])
            s15, s30 = summarise(rows["15s_retries_off"]), summarise(rows["30s_retries_off"])
            out["15s_minus_30s_both_retries_off"] = boot_diff(s15[0], s15[1], s30[0], s30[1])
            res[f"chunks|{model}|{lang}"] = out
            print("chunks", model, lang, out, flush=True)
    json.dump(res, open(f"{OUT}/results.json", "w"), ensure_ascii=False, indent=1)


def fmt(t):
    return f"{t[0]:.1f} [{t[1]:.1f}, {t[2]:.1f}]"


def report():
    """Merges results.json from the directories in RESULT_DIRS (comma separated) into markdown tables on stdout."""
    res = {}
    for d in E["RESULT_DIRS"].split(","):
        p = f"{d}/results.json"
        if os.path.exists(p):
            res.update(json.load(open(p, encoding="utf-8")))
    out = []
    out.append("### Retries on vs off (baseline build, greedy, 4 threads)\n")
    out.append("| model | clips | WER retries on | WER retries off | off minus on | loops on/off | empty on/off | fallbacks on | identical text |")
    out.append("|---|---|---|---|---|---|---|---|---|")
    for k, v in sorted(res.items()):
        if k.startswith("retries|"):
            _, m, l = k.split("|")
            out.append(f"| {m} ({l}) | {v['n_clips']} | {fmt(v['on']['wer'])} | {fmt(v['off']['wer'])} | {fmt(v['off_minus_on'])} | {v['on']['loops']}/{v['off']['loops']} | {v['on']['empty']}/{v['off']['empty']} | {v['on']['fallbacks']} | {v['identical']}/{v['n_clips']} |")
    out.append("\n### Chunk length (long files cut and stitched like the worker does)\n")
    out.append("| model | files / min | 30 s retries on | 30 s retries off | 15 s retries off | 15 s minus 30 s (both off) | loops 30on/30off/15off |")
    out.append("|---|---|---|---|---|---|---|")
    for k, v in sorted(res.items()):
        if k.startswith("chunks|"):
            _, m, l = k.split("|")
            out.append(f"| {m} ({l}) | {v['n_files']} / {v['minutes']} | {fmt(v['30s_retries_on']['wer'])} | {fmt(v['30s_retries_off']['wer'])} | {fmt(v['15s_retries_off']['wer'])} | {fmt(v['15s_minus_30s_both_retries_off'])} | {v['30s_retries_on']['loops']}/{v['30s_retries_off']['loops']}/{v['15s_retries_off']['loops']} |")
    out.append("\n### Retries on / off / capped (at most 3 attempts: `-tpi 0.4`) and chunk length, with CPU time\n")
    out.append("| model | variant | WER | loops | fallbacks | CPU s | minus 30 s retries on |")
    out.append("|---|---|---|---|---|---|---|")
    for k, v in sorted(res.items()):
        if k.startswith("capped|"):
            _, m, l = k.split("|")
            for name in ("30s_on", "30s_off", "30s_capped", "15s_on", "15s_off", "15s_capped"):
                d = fmt(v[f"{name}_minus_30s_on"]) if f"{name}_minus_30s_on" in v else "-"
                out.append(f"| {m} ({l}), {v['minutes']} min | {name.replace('_', ' ')} | {fmt(v[name]['wer'])} | {v[name]['loops']} | {v[name]['fallbacks']} | {v[name]['cpu_s']} | {d} |")
    out.append("\n### Baseline build vs dot-product build (fp16 vector arithmetic), same clips\n")
    out.append("| model | retries | clips | WER baseline | WER dot-product | dot minus baseline | identical text | loops b/d |")
    out.append("|---|---|---|---|---|---|---|---|")
    for k, v in sorted(res.items()):
        if k.startswith("kernel|"):
            _, m, l, r = k.split("|")
            out.append(f"| {m} ({l}) | {r.replace('_', ' ')} | {v['n_clips']} | {fmt(v['baseline']['wer'])} | {fmt(v['dotprod']['wer'])} | {fmt(v['dot_minus_base'])} | {v['identical']}/{v['n_clips']} | {v['baseline']['loops']}/{v['dotprod']['loops']} |")
    print("\n".join(out))


if __name__ == "__main__":
    if sys.argv[1] == "report":
        report(); sys.exit(0)
    main(sys.argv[1])
