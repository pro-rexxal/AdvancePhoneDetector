import numpy as np, sim
for label, kw in [("muffled drawer (-20 dB)", dict(gain=0.002)),
                  ("very muffled (-30 dB)", dict(gain=0.0006)),
                  ("noisy room (7x noise)", dict(noise=0.02))]:
    errs=[]; fails=0
    for t in range(8):
        d=sim.rng.uniform(0.8,4); az=sim.rng.uniform(0,6.28); el=sim.rng.uniform(-.6,.3)
        T=d*np.array([np.cos(el)*np.sin(az),np.cos(el)*np.cos(az),np.sin(el)])
        try:
            x,n=sim.run(T,**kw)
            if n < 6 or not np.isfinite(x).all(): fails+=1; continue
            errs.append(np.linalg.norm(x[:3]-T))
        except Exception: fails+=1
    e=np.array(errs)*100
    print(f"{label}: median {np.median(e) if len(e) else -1:.1f} cm, max {e.max() if len(e) else -1:.1f} cm, 'not found' {fails}/8")
