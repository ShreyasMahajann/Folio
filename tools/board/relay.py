"""Connects the board server to the website, so the tablet works from any Wi-Fi.

The website keeps two collections in MongoDB: "board" holds what the tablet shows, "board_commands"
gets a document for each tap. This side writes the first and watches the second over one open
connection, so a tap arrives at once and nothing polls. Needs pymongo.
"""
import datetime
import hashlib
import json
import re
import threading
import time

try:
    import pymongo
except ImportError:
    pymongo = None

HEARTBEAT = 30  # seconds; the website calls the laptop gone after 90
STALE = 30      # an older command is dropped: nothing opens by itself when the laptop wakes up


def mongo_uri(env_file):
    """MONGO_URI from the website's .env file, or None."""
    try:
        found = re.search(r'^MONGO_URI=["\']?([^"\'\r\n]+)', open(env_file, encoding="utf-8").read(), re.M)
    except OSError:
        return None
    return found.group(1) if found else None


def fresh(at, now):
    return abs((now - at).total_seconds()) <= STALE


def now_utc():
    return datetime.datetime.now(datetime.timezone.utc).replace(tzinfo=None)  # as pymongo returns dates


def forever(name, work):
    """Runs work again and again; after a lost connection it waits and starts over."""
    def loop():
        while True:
            try:
                work()
            except Exception as e:  # the network comes and goes with the laptop's sleep
                print("relay %s: %s" % (name, type(e).__name__), flush=True)
                time.sleep(5)
    threading.Thread(target=loop, daemon=True, name="relay-" + name).start()


def start(uri, state, files, act):
    """state() is what the board shows, files(state) gives (path, type, bytes), act(path) does a command."""
    if pymongo is None:
        raise RuntimeError("pymongo is missing: pip install \"pymongo[srv]\"")
    db = pymongo.MongoClient(uri, serverSelectionTimeoutMS=8000, connect=False)["website"]
    tapped = threading.Event()  # sends the result of a tap at once, not at the next look

    def push():
        sent_files, sent, beat, busy = {}, "", 0.0, 0.0
        while True:
            s = state()
            s["books"] = []  # a book is too large for the website; those stay on the local network
            text = json.dumps(s, sort_keys=True)
            sig = hashlib.md5(text.encode("utf-8")).hexdigest()[:12]
            if sig != sent:
                for path, kind, data in files(s):  # before the state, which makes the tablet ask for them
                    if sent_files.get(path) != data:
                        db.board.replace_one({"_id": "file:" + path}, {"type": kind, "data": data}, upsert=True)
                        sent_files[path] = data
            if sig != sent or time.time() - beat > HEARTBEAT:
                db.board.replace_one({"_id": "state"}, {"json": text, "sig": sig, "seen": now_utc()}, upsert=True)
                sent, beat = sig, time.time()
            if tapped.wait(.25 if time.time() < busy else 1):
                tapped.clear()
                busy = time.time() + 2  # Spotify needs a moment to change its song: look more often

    def listen():
        with db.board_commands.watch([{"$match": {"operationType": "insert"}}]) as changes:
            for change in changes:
                c = change["fullDocument"]
                if fresh(c["at"], now_utc()):
                    try:
                        act(c["path"])
                    except Exception as e:  # one bad command must not stop the next
                        print("command %s: %s" % (c["path"], e), flush=True)
                    tapped.set()

    forever("push", push)
    forever("listen", listen)


if __name__ == "__main__":
    t = now_utc()
    assert fresh(t, t) and not fresh(t - datetime.timedelta(minutes=5), t)
    print("ok")
