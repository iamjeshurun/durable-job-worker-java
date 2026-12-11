import json
from pathlib import Path
rows = [json.loads(Path(f"reports/recovery-{p}.json").read_text()) for p in ("lookup", "blind")]
s = rows[0]
md = [f"# M4: recovery policies under dropped responses (seed {s['seed']}, {s['jobs']} jobs, drop rate 20%)", "",
      "Idempotent in-process contract ledger. All jobs are enqueued at once and drained by one delivery worker.",
      "Queue delay = done time minus enqueue time (database clock).", "",
      "| policy | dropped | duplicate effects | not done | POSTs | GETs | throughput jobs/s | delay p50 s | delay p95 s | max s |",
      "|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|"]
for r in rows:
    md.append(f"| {r['policy']} | {r['dropped']} | {r['duplicate_effects']} | {r['not_done']} | {r['posts']} | {r['gets']} | "
              f"{r['throughput_jobs_per_s']:.1f} | {r['delay_p50_s']:.2f} | {r['delay_p95_s']:.2f} | {r['delay_max_s']:.2f} |")
md += ["", "Not covered here: fencing on/off with stale workers (exercised functionally in LeaseFencingTest), crash schedules,",
       "and the non-idempotent counterexample (RetryPolicyBlindTest). Timings are from one loaded Mac and are illustrative."]
Path("reports/recovery.md").write_text("\n".join(md) + "\n")
print("\n".join(md))
