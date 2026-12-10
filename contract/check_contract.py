"""Check shared vectors, optionally exercising a fresh local Rails or fixture ledger."""
import argparse
import hashlib
import json
from pathlib import Path
from urllib.error import HTTPError
from urllib.parse import urlparse
from urllib.request import Request, urlopen


def require(condition, message):
    if not condition:
        raise ValueError(message)


def check_vectors(data):
    for vector in data["vectors"]:
        request = vector["request"]
        lines = sorted([line["account"], line["direction"], line["amount_cents"]]
                       for line in request["entries"])
        canonical = json.dumps([request["currency"], request["effective_date"], lines],
                               separators=(",", ":"))
        require(canonical == vector["canonical"], vector["name"] + ": canonical mismatch")
        require(hashlib.sha256(canonical.encode()).hexdigest() == vector["sha256"],
                vector["name"] + ": digest mismatch")


def exercise(base_url, data):
    require(urlparse(base_url).hostname in {"localhost", "127.0.0.1", "::1"},
            "Use a fresh local test ledger.")
    vectors = {v["name"]: v for v in data["vectors"]}
    payloads = {name: v["request"] for name, v in vectors.items()} | data["invalid"]
    original = vectors["original"]
    uid = original["request"]["operation_id"]
    receipt = None
    for method, name, status, outcome in data["http_steps"]:
        url = base_url.rstrip("/") + "/api/operations"
        if method == "GET":
            url += "/" + uid
        payload = json.dumps(payloads[name]).encode() if name else None
        request = Request(url, data=payload, method=method,
                          headers={"Content-Type": "application/json"})
        try:
            response = urlopen(request, timeout=5)
        except HTTPError as error:
            response = error
        with response:
            require(response.status == status, f"{method} {name}: expected {status}, got {response.status}")
            result = json.load(response)
        if status >= 400:
            require(result.get("error") == outcome, f"{name}: wrong error")
        else:
            require(result.get("operation_id") == uid and result.get("status") == "posted"
                    and result.get("request_digest") == original["sha256"]
                    and type(result.get("ledger_seq")) is int, "Incorrect posted receipt")
            if receipt is not None:
                require(result == receipt, "Receipt changed on replay")
            receipt = result


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--local-url", help="fresh disposable fixture or Rails ledger")
    args = parser.parse_args()
    data = json.loads(Path(__file__).with_name("fixtures").joinpath("operations.json").read_text())
    check_vectors(data)
    print("3 digest vectors passed")
    if args.local_url:
        exercise(args.local_url, data)
        print("8 HTTP conformance steps passed")
