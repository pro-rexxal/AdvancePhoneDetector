"""End-to-end simulation of the spin-scan method (mirrors the Kotlin code).

Finder plays N up-chirps, hidden plays N down-chirps, both record everything.
Distance per pair k: d = c/2 * (dA - dB). User spins with arm out, so the finder
phone moves on a ~0.6 m sphere; distances vs pointing direction give the 3D spot.
"""
import numpy as np

FS = 48000; C = 343.0; CL = 4096
BAND = {True: (15500.0, 17500.0), False: (18000.0, 20000.0)}  # True = finder
PER = {True: 800, False: 900}; N, FIN_AT, HID_AT = 16, 700, 1000
rng = np.random.default_rng(1)

def ms(m): return int(FS * m / 1000)

def chirp(up):
    n = np.arange(CL); t = n / FS; dur = CL / FS
    f0, f1 = BAND[up]; k = (f1 - f0) / dur
    w = 0.5 - 0.5 * np.cos(2 * np.pi * n / (CL - 1))
    return (w * np.sin(2 * np.pi * (f0 * t + 0.5 * k * t * t))).astype(np.float32)

def corr(sig, tmpl):
    """Envelope of the matched filter (analytic signal): smooth, no carrier ripple."""
    n = 1 << int(np.ceil(np.log2(len(sig) + len(tmpl))))
    X = np.fft.fft(sig, n) * np.conj(np.fft.fft(tmpl, n))
    X[n // 2 + 1:] = 0; X[1:n // 2] *= 2
    c = np.fft.ifft(X)
    return np.abs(c[: len(sig) - len(tmpl)])

def peak_in(c, a, b, noise, thr=8.0):
    a = max(0, a); b = min(len(c), b)
    if b - a < 10: return None
    seg = c[a:b]; i = int(np.argmax(seg)); m = seg[i]
    if m / noise < thr: return None
    # direct path = earliest local max >= 50% of the strongest (echoes come later)
    j = max(1, i - ms(5))
    while j < i:
        if seg[j] >= 0.5 * m and seg[j] >= seg[j - 1] and seg[j] >= seg[j + 1]: break
        j += 1
    frac = 0.0
    if 0 < j < len(seg) - 1:
        y0, y1, y2 = seg[j - 1], seg[j], seg[j + 1]; den = y0 - 2 * y1 + y2
        if den != 0: frac = 0.5 * (y0 - y2) / den
    return a + j + frac, m / noise

def analyse(sig, own_up, own_at, other_first_guess=None):
    """Returns own chirp times (abs index) and other chirp times with relative slot."""
    co = corr(sig, chirp(own_up)); cx = corr(sig, chirp(not own_up))
    no = np.median(co) + 1e-9; nx = np.median(cx) + 1e-9
    own = {}
    for k in range(N):
        s = ms(own_at + k * PER[own_up])
        p = peak_in(co, s - ms(20), s + ms(400), no)
        if p: own[k] = p[0]
    # blank own chirps
    cxb = cx.copy()
    # separate bands: only blank where the loud own chirp physically overlaps
    for t in own.values(): cxb[max(0, int(t) - CL - ms(3)): int(t) + CL + ms(3)] = 0
    # comb: add up every slot spaced one period apart -> 14x stronger timing lock
    P = ms(PER[not own_up]); comb = np.zeros(P)
    for m in range(len(cxb) // P):
        comb += cxb[m * P:(m + 1) * P]
    phase = int(np.argmax(comb))
    other = {}
    slots = len(cxb) // P + 1
    for m in range(slots):                      # pass 1: confident beeps
        s = phase + m * P
        p = peak_in(cxb, s - ms(6), s + ms(6), nx, thr=5.0)
        if p: other[m] = p[0]
    for _ in range(2):                          # pass 2: weak beeps guided by neighbours
        for m in range(slots):
            if m in other: continue
            nb = [(abs(j - m), j) for j in other if abs(j - m) <= 2]
            if not nb: continue
            j = min(nb)[1]; pred = other[j] + (m - j) * P
            p = peak_in(cxb, int(pred) - ms(2.5), int(pred) + ms(2.5), nx, thr=3.5)
            if p: other[m] = p[0]
    if not other: return own, {}
    base = min(other); other = {m - base: t for m, t in other.items()}
    return own, other

def pair(ownF, hidF, ownH, finH):
    best = None
    for a in range(-3, 4):
        for b in range(-3, 4):
            ds = []
            for k in range(N):
                if k in ownF and (k - b) in hidF and k in ownH and (k - a) in finH:
                    dA = hidF[k - b] - ownF[k]; dB = ownH[k] - finH[k - a]
                    ds.append((k, C / 2 * (dA - dB) / FS))
            if len(ds) < 4: continue
            d = np.array([x[1] for x in ds])
            if not (0.03 < np.median(d) < 8.5): continue
            score = np.median(np.abs(d - np.median(d)))
            if best is None or score < best[0]: best = (score, ds)
    return best[1] if best else []

def solve(fs_dirs, d):
    keep = np.ones(len(d), bool)
    for _ in range(3):                      # robust: drop bad beeps and refit
        x = solve1(fs_dirs[keep], d[keep])
        sd = np.cross(fs_dirs, [0, 0, 1.0]); sd /= np.linalg.norm(sd, axis=1)[:, None] + 1e-9
        r = np.abs(np.linalg.norm(x[:3] - x[3] * fs_dirs - x[4] * sd, axis=1) - d)
        lim = max(0.05, 3 * np.median(r[keep]))
        new = r < lim
        if new.sum() < 6 or (new == keep).all(): break
        keep = new
    return x

def solve1(fs_dirs, d):
    """Fit T (3D) and arm radius r: d_k = |T - r f_k|, with a soft prior r ~ 0.6 m."""
    side = np.cross(fs_dirs, [0, 0, 1.0]); side /= np.linalg.norm(side, axis=1)[:, None] + 1e-9
    def res(x):
        T, r, s = x[:3], x[3], x[4]          # s = shoulder offset (sign = which hand)
        pos = r * fs_dirs + s * side
        return np.r_[np.linalg.norm(T - pos, axis=1) - d, 0.5 * (r - 0.6), 0.3 * s]
    best = None
    R0 = np.median(d)
    for az in np.radians(np.arange(0, 360, 45)):
        for el in np.radians((-50, -20, 0, 25)):
            x = np.r_[R0 * np.array([np.cos(el) * np.sin(az), np.cos(el) * np.cos(az), np.sin(el)]), 0.6, 0.0]
            lam = 1e-2
            def cost(v):   # Cauchy loss: one bad echo can't drag the answer away
                q = res(v); return np.sum(np.log1p((q / 0.05) ** 2))
            for _ in range(40):
                r0 = res(x); w = np.sqrt(1 / (1 + (r0 / 0.05) ** 2))
                J = np.zeros((len(r0), 5))
                for i in range(5):
                    dx = np.zeros(5); dx[i] = 1e-5; J[:, i] = (res(x + dx) - r0) / 1e-5
                Jw = J * w[:, None]; rw = r0 * w
                A = Jw.T @ Jw; g = Jw.T @ rw
                step = np.linalg.solve(A + lam * np.diag(np.diag(A) + 1e-9), -g)
                if cost(x + step) < cost(x): x = x + step; lam *= 0.5
                else: lam *= 4
            err = cost(x)
            if best is None or err < best[0]: best = (err, x)
    return best[1]

def run(target, r_arm=0.62, L_ms=180, latF=120, latH=210, ppm=40, noise=0.003, gain=0.02, walls=True):
    total_F, total_H = 16800, 16000
    F = np.zeros(ms(total_F) + 5000, np.float32); H = np.zeros(ms(total_H) + 5000, np.float32)
    dirs = []
    for k in range(N):
        # finder pointing: full spin + arm waving up/down
        th = 2 * np.pi * k / N; ph = np.radians(25 * np.sin(3 * th))
        f = np.array([np.cos(ph) * np.sin(th), np.cos(ph) * np.cos(th), np.sin(ph)])
        pos = r_arm * f
        # measurement noise in sensor direction (1.5 deg)
        dirs.append(f + rng.normal(0, 0.026, 3))
        d = np.linalg.norm(target - pos)
        tF = ms(FIN_AT + k * PER[True]) + ms(latF)         # finder own chirp (finder clock)
        tHh = ms(HID_AT + k * PER[False]) + ms(latH)       # hidden own chirp (hidden clock)
        for sig, t, up, amp in ((F, tF, True, 1.0), (H, tHh, False, 1.0)):
            sig[t:t + CL] += 0.95 * chirp(up)
        # cross arrivals (hidden clock offset = L, with drift)
        delay = d / C * FS
        tF_at_H = (tF - ms(L_ms)) * (1 + ppm * 1e-6) + delay
        tH_at_F = tHh / (1 + ppm * 1e-6) + ms(L_ms) + delay
        paths = [(1.0, 0.0)] + ([(0.7, 0.9), (0.5, 1.7), (0.4, 2.6)] if walls else [])
        for amp, extra in paths:
            for sig, t, up in ((H, tF_at_H, True), (F, tH_at_F, False)):
                ex = t + extra / C * FS; i0 = int(np.floor(ex)); fr = ex - i0
                c = chirp(up); sh = (1 - fr) * c + fr * np.r_[0, c[:-1]]
                sig[i0:i0 + CL] += gain * amp / max(d, .2) * sh
    F += rng.normal(0, noise, F.shape); H += rng.normal(0, noise, H.shape)
    F = np.clip(F, -1, 1); H = np.clip(H, -1, 1)          # ADC clipping
    # speaker distortion: own chirp leaks a little energy everywhere (-45 dB)
    F += 0.005 * np.sign(F) * (np.abs(F) > 0.5); H += 0.005 * np.sign(H) * (np.abs(H) > 0.5)
    ownF, hidF = analyse(F, True, FIN_AT); ownH, finH = analyse(H, False, HID_AT)
    pr = pair(ownF, hidF, ownH, finH)
    ks = [p[0] for p in pr]; d = np.array([p[1] for p in pr])
    D = np.array(dirs)[ks]; D /= np.linalg.norm(D, axis=1)[:, None]
    x = solve(D, d)
    return x, len(pr)

if __name__ == "__main__":
    errs = []
    for trial in range(12):
        dist = rng.uniform(0.8, 5); az = rng.uniform(0, 2 * np.pi); el = rng.uniform(-0.6, 0.3)
        T = dist * np.array([np.cos(el) * np.sin(az), np.cos(el) * np.cos(az), np.sin(el)])
        x, n = run(T, L_ms=rng.uniform(30, 300), latF=rng.uniform(40, 250), latH=rng.uniform(40, 250))
        e = np.linalg.norm(x[:3] - T); errs.append(e)
        print(f"target {np.round(T,2)}  est {np.round(x[:3],2)}  r={x[3]:.2f}  pairs={n}  err={e*100:.1f} cm")
    print(f"median error {np.median(errs)*100:.1f} cm, max {np.max(errs)*100:.1f} cm")
