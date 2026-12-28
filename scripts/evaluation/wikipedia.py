"""What the evaluation scripts share: polite access to English Wikipedia's API, times and hashes."""
import datetime as dt
import json
import time
import urllib.error
import urllib.parse
import urllib.request

API = "https://en.wikipedia.org/w/api.php?"
USER_AGENT = "edit-war-radar/1.0 (https://github.com/Lisalic/edit-war-radar)"
SECONDS_BETWEEN_REQUESTS = 7.6      # anonymous clients may ask 10 times a minute
REVERT_TAGS = ("mw-undo", "mw-rollback", "mw-manual-revert")

_last_request = 0.0


def query(**parameters) -> dict:
    """One API request; waits for its turn, and through refusals and broken connections."""
    global _last_request
    url = API + urllib.parse.urlencode({"action": "query", "format": "json", "formatversion": 2, **parameters})
    while True:
        time.sleep(max(0.0, _last_request + SECONDS_BETWEEN_REQUESTS - time.time()))
        _last_request = time.time()
        try:
            with urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": USER_AGENT}), timeout=40) as r:
                return json.load(r)
        except urllib.error.HTTPError as e:
            if e.code not in (429, 503):
                raise
            time.sleep(int(e.headers.get("retry-after") or 30) + 2)
        except (urllib.error.URLError, TimeoutError):
            time.sleep(20)


def to_ms(iso: str) -> int:
    return int(dt.datetime.fromisoformat(iso.replace("Z", "+00:00")).timestamp() * 1000)


def to_iso(ms: int) -> str:
    return dt.datetime.fromtimestamp(ms / 1000, dt.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def base36(hexadecimal: str) -> str:
    """The API gives a text's SHA-1 in base 16, the event stream in base 36."""
    n, digits = int(hexadecimal, 16), ""
    while n:
        n, digit = divmod(n, 36)
        digits = "0123456789abcdefghijklmnopqrstuvwxyz"[digit] + digits
    return digits.rjust(31, "0")
