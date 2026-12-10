"""Run against a dedicated worker with no other active clients or pending jobs."""
import json
import time
import uuid
from concurrent.futures import ThreadPoolExecutor
from urllib.request import Request, urlopen
from urllib.error import HTTPError

def call(path, body=None, status=200):
    data = None if body is None else json.dumps(body).encode()
    request = Request("http://127.0.0.1:18303/jobs" + path, data=data,
                      headers={"Content-Type": "application/json"})
    try:
        response = urlopen(request, timeout=15)
    except HTTPError as error:
        response = error
    with response:
        assert response.status == status, (path, response.status, response.read())
        return json.load(response)

def enqueue(i):
    return call("", {"operationId":str(uuid.uuid4()), "payload":{"index":i}})["id"]

def finish(job, owner, status=200):
    return call("/" + job["id"] + "/complete",
                {"owner":owner, "fence":job["fence"], "result":{"by":owner}}, status)

job_id = enqueue(-1)
a = call("/claim", {"owner":"A","leaseMillis":100})
assert a["id"] == job_id
time.sleep(.15)
b = call("/claim", {"owner":"B","leaseMillis":30000})
assert b["id"] == job_id and b["fence"] == a["fence"] + 1
finish(a, "A", 409)
finish(b, "B")
finish(b, "B", 409)
stored = call("/" + job_id)
assert stored["state"] == "done" and json.loads(stored["result"]) == {"by":"B"}
print("Expired worker rejected; current owner completed once", flush=True)

with ThreadPoolExecutor(8) as pool:
    expected = set(pool.map(enqueue, range(1000)))

def drain(owner):
    completed = []
    while True:
        job = call("/claim", {"owner":owner,"leaseMillis":60000})
        if not job:
            return completed
        finish(job, owner)
        completed.append(job["id"])

with ThreadPoolExecutor(4) as pool:
    completed = [job for group in pool.map(drain, ["A","B","C","D"]) for job in group]
assert len(completed) == 1000 and set(completed) == expected
print("Four concurrent clients claimed and completed all 1,000 unique jobs once")
