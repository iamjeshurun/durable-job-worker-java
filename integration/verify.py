"""Run from the worker repository, with ledger-rails checked out alongside it."""
import json
import subprocess
import time
import uuid
from datetime import datetime, timezone
from pathlib import Path
from urllib.request import Request, urlopen
from urllib.error import URLError

ROOT = Path(__file__).resolve().parents[1]
compose = ["docker","compose","-f",str(ROOT/"integration/compose.yaml"),"-p","day3"+uuid.uuid4().hex[:10]]
def cmd(*args):
    return subprocess.check_output(compose + list(args), text=True).strip()
def sql(service, statement):
    return cmd("exec","-T",service,"psql","-XAt","-v","ON_ERROR_STOP=1","-U","postgres","-c",statement)
def until(fn, seconds=90):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        result = fn()
        if result:
            return result
        time.sleep(.15)
    raise TimeoutError(fn)
def one_run(mode, base, vector):
    op = str(uuid.uuid4())
    payload = dict(vector["request"], operation_id=op)
    data = json.dumps({"operationId":op,"payload":payload}).encode()
    def enqueue():
        try:
            with urlopen(Request(base+"/jobs",data=data,headers={"Content-Type":"application/json"}),timeout=2) as resp:
                return json.load(resp)["id"]
        except (URLError,TimeoutError,ConnectionError):
            return None
    job = until(enqueue)
    def job_state():
        return json.loads(sql("workerdb",f"""SELECT row_to_json(j) FROM
          (SELECT state, fence, attempts,result FROM jobs WHERE id='{job}') j"""))
    def ledger_state():
        return json.loads(sql("ledgerdb",f"""SELECT json_build_object(
          'operations',(SELECT count(*) FROM operations WHERE operation_id='{op}'),
          'entries',count(*),'net_cents',sum(CASE direction WHEN 'debit' THEN amount_cents ELSE -amount_cents END),
          'lines',json_agg(json_build_array(account,direction,amount_cents) ORDER BY account))
          FROM entries WHERE operation_id='{op}'"""))
    if mode=="drop":
        until(lambda: job_state()["state"]=="unknown")
    else:
        until(lambda: sql("workerdb","SELECT count(*) FROM pg_stat_activity WHERE wait_event='PgSleep' AND query LIKE 'UPDATE jobs SET state=%'")=="1")
    cmd("kill","-s","SIGKILL","worker")
    before=job_state()
    assert before["state"]==("unknown" if mode=="drop" else "submitted") and before["result"] is None,before
    ledger_before=ledger_state()
    assert ledger_before=={"operations":1,"entries":2,"net_cents":0,"lines":[["CASH","debit",1250],["CLEARING","credit",1250]]},ledger_before
    cmd("start","worker")
    until(lambda: job_state()["state"]=="done")
    after=job_state()
    assert after["attempts"]==2 and after["fence"]==before["fence"]+1,after
    assert ledger_state()==ledger_before
    log=cmd("logs","--no-log-prefix","proxy")
    events=[json.loads(line) for line in log.splitlines() if line.startswith("{")]
    events=[e for e in events if e["receipt"].get("operation_id")==op]
    assert [(e["method"],e["status"],e["dropped"]) for e in events]==[("POST",201,mode=="drop"),("GET",200,False)],events
    assert events[0]["receipt"]==events[1]["receipt"]==after["result"]
    assert after["result"]["request_digest"]==vector["sha256"]
    return dict(scenario=mode, job_id=job, operation_id=op, worker_stop="SIGKILL", before_restart=before,
                after_restart=after,http=events,ledger_before_restart=ledger_before,ledger_after_recovery=ledger_state())

def main():
    vector=json.loads((ROOT/"contract/fixtures/operations.json").read_text())["vectors"][0]
    try:
        subprocess.run(compose+["up","--build","-d"],check=True)
        base="http://"+cmd("port","worker","8080")
        # Wait for Rails to boot before causing the only intentional transport failure.
        until(lambda: cmd("exec","-T","proxy","python","-c",
             "import http.client; c=http.client.HTTPConnection('ledger',3000,timeout=1)\ntry:\n c.request('GET','/api/operations/absent'); print(int(c.getresponse().status==404))\nexcept OSError: print(0)")=="1")
        runs=[one_run("drop",base,vector)]
        # Test-only marker: hold the local completion transaction open after an actual HTTP receipt.
        sql("workerdb","""CREATE FUNCTION delay_first_done() RETURNS trigger LANGUAGE plpgsql AS $$
          BEGIN IF NEW.state='done' AND OLD.attempts=1 THEN PERFORM pg_sleep(12); END IF; RETURN NEW; END $$;
          CREATE TRIGGER pause_done BEFORE UPDATE ON jobs FOR EACH ROW EXECUTE FUNCTION delay_first_done();""")
        runs.append(one_run("kill-before-local-commit","http://"+cmd("port","worker","8080"),vector))
        out=ROOT/"reports/day3-recovery.json"
        out.parent.mkdir(exist_ok=True)
        evidence=dict(verified_at=datetime.now(timezone.utc).isoformat(), environment="isolated local Docker Compose",
                      ledger_revision=subprocess.check_output(["git","-C",str(ROOT.parent/"ledger-rails"),"rev-parse","HEAD"],text=True).strip(),
                      runs=runs)
        out.write_text(json.dumps(evidence,indent=2)+"\n")
        print(out,flush=True)
    except Exception:
        print(cmd("logs","--tail","35","worker","proxy"), flush=True)
        raise
    finally:
        subprocess.run(compose+["down","-v"],check=True)

if __name__=="__main__":
    main()
