"""Démonstration de la convention CG_PROGRESS (F-293) en Python, sans dépendance : une collecte de N lots."""
import json
import os
import sys
import time

N = int(sys.argv[1]) if len(sys.argv) > 1 else 5
PAUSE = float(sys.argv[2]) if len(sys.argv) > 2 else 0.2
FAIL_AT = int(sys.argv[3]) if len(sys.argv) > 3 else 0

d = os.environ.get("CG_PROGRESS_DIR") or os.path.join(os.path.expanduser("~"), ".claude-gateway", "progress")
os.makedirs(d, exist_ok=True)
path = os.path.join(d, "demo-collecte.jsonl")


def progress(**fields):
    # Une ligne courte ajoutée d'un coup : atomique en pratique, lisible pendant l'écriture.
    with open(path, "a", encoding="utf-8") as f:
        f.write(json.dumps(fields, ensure_ascii=False) + "\n")


progress(name="Collecte de démonstration", total=N, unit="lots", pid=os.getpid())
try:
    for i in range(1, N + 1):
        progress(done=i - 1, step=f"Lot {i}")
        if FAIL_AT and i == FAIL_AT:
            raise RuntimeError(f"lot {i} illisible")
        print(f"lot {i} collecté", flush=True)
        time.sleep(PAUSE)
    progress(done=N, state="done", exit=0)
except Exception as e:  # noqa: BLE001 - la démonstration publie l'échec, quel qu'il soit
    progress(state="failed", exit=1, msg=str(e))
    sys.exit(1)
