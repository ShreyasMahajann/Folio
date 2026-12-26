"""Knows which playlists hold the song that plays, adds it to one, and starts a playlist, through the Spotify Web API.

Only this needs the API: everything else on the board talks to the Spotify app itself. Set up once:
create an app on developer.spotify.com with the redirect address REDIRECT, then open
http://127.0.0.1:8765/spotify/login?client_id=<its Client ID> on the laptop. The login has no client
secret (PKCE) and lasts 180 days; it is kept in FILE, outside the repository.
"""
import base64
import hashlib
import json
import os
import random
import re
import secrets
import threading
import time
import urllib.error
import urllib.parse
import urllib.request

FILE = os.path.join(os.environ.get("LOCALAPPDATA", ""), "TabletBoard", "spotify.json")
REDIRECT = "http://127.0.0.1:%s/spotify/callback" % os.environ.get("BOARD_PORT", "8765")
SCOPES = ("user-read-currently-playing user-read-playback-state user-modify-playback-state "
          "playlist-read-private playlist-read-collaborative "
          "playlist-modify-private playlist-modify-public user-library-read user-library-modify")
LIKED = "liked"
KEEP = 120  # seconds until the list of playlists is read again; opening it on the board does so at once

_lock = threading.Lock()
_pending = {}  # state of a started login: (client id, verifier)
_access = ["", 0.0]  # access token and when it ends
_lists = {"at": 0.0, "found": None}  # None: not signed in
_songs = {}  # playlist id: (snapshot, addresses of its songs)
_songs_lock = threading.Lock()
_now = {"asked": None, "key": "", "uris": (), "liked": False}  # the song that plays, as Spotify knows it
_covers = {}  # playlist id: (address, picture)


def _saved():
    try:
        with open(FILE, encoding="utf-8") as f:
            return json.load(f)
    except (OSError, ValueError):
        return {}


def _token(**form):
    """Asks for tokens and keeps them. A new refresh token replaces the old one, which then ends."""
    body = urllib.parse.urlencode(form).encode()
    with urllib.request.urlopen("https://accounts.spotify.com/api/token", body, timeout=10) as r:
        got = json.load(r)
    refresh = got.get("refresh_token") or form.get("refresh_token")
    os.makedirs(os.path.dirname(FILE), exist_ok=True)
    with open(FILE + ".new", "w", encoding="utf-8") as f:
        json.dump({"client_id": form["client_id"], "refresh_token": refresh}, f)
    os.replace(FILE + ".new", FILE)
    _access[:] = [got["access_token"], time.time() + got["expires_in"] - 60]


def login_url(client_id):
    """Spotify's page where the owner allows the board, or None for something that is no Client ID."""
    client_id = client_id or _saved().get("client_id", "")
    if not re.fullmatch(r"[0-9a-f]{32}", client_id):
        return None
    verifier, state = secrets.token_urlsafe(64), secrets.token_urlsafe(16)
    _pending.clear()
    _pending[state] = (client_id, verifier)
    challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).rstrip(b"=").decode()
    return "https://accounts.spotify.com/authorize?" + urllib.parse.urlencode({
        "client_id": client_id, "response_type": "code", "redirect_uri": REDIRECT, "state": state,
        "scope": SCOPES, "code_challenge_method": "S256", "code_challenge": challenge})


def finish_login(code, state):
    """Called with what Spotify sent back. Only an answer to a login started here counts."""
    client_id, verifier = _pending.pop(state, (None, None))
    if not client_id or not code:
        return False
    try:
        with _lock:
            _token(grant_type="authorization_code", code=code, redirect_uri=REDIRECT,
                   client_id=client_id, code_verifier=verifier)
    except OSError:
        return False
    _lists["at"] = 0.0
    return True


def _call(method, path, body=None):
    """One API request; the answer as JSON, or None when it is empty."""
    with _lock:
        if time.time() > _access[1]:
            saved = _saved()
            _token(grant_type="refresh_token", refresh_token=saved["refresh_token"], client_id=saved["client_id"])
    request = urllib.request.Request("https://api.spotify.com/v1" + path, method=method,
                                     data=json.dumps(body).encode() if body is not None else None,
                                     headers={"Authorization": "Bearer " + _access[0], "Content-Type": "application/json"})
    with urllib.request.urlopen(request, timeout=10) as r:
        data = r.read()
    try:
        return json.loads(data)
    except ValueError:
        return None


def _pages(path, limit=50):
    """Every entry of a paged list."""
    offset = 0
    while True:
        page = _call("GET", "%s%slimit=%d&offset=%d" % (path, "&" if "?" in path else "?", limit, offset))
        yield from page["items"]
        offset += limit
        if offset >= page["total"]:
            return


def _read_lists():
    try:
        me = _call("GET", "/me")["id"]
        own = [p for p in _pages("/me/playlists") if p and (p["owner"]["id"] == me or p["collaborative"])]
        found = [{"id": LIKED, "name": "Liked Songs"}] + [{"id": p["id"], "name": p["name"]} for p in own]
        _lists["found"] = _lists["found"] or found  # the first time the names show before the covers are there
        for p in own:
            _read_cover(p["id"], p.get("images"))
        _lists["found"] = list(found)  # a new list: server.py then draws the covers again
        _read_songs(own)
    except urllib.error.HTTPError as e:
        if e.code in (400, 401):  # the login ended or was taken back
            _lists["found"] = None
    except (OSError, KeyError, TypeError, ValueError):
        pass  # offline: the last list stays


def _read_songs(own):
    """Reads the songs of each playlist that changed since the last time."""
    with _songs_lock:
        for p in own:
            if _songs.get(p["id"], ("",))[0] == p["snapshot_id"]:
                continue
            try:
                entries = _pages("/playlists/%s/items?fields=total,items(item(uri))" % p["id"], 100)
                _songs[p["id"]] = (p["snapshot_id"], {(e.get("item") or {}).get("uri") for e in entries})
            except urllib.error.HTTPError as e:
                if e.code == 429:  # too many requests: go on at the next reading
                    return


def _read_now(key, song):
    """Asks Spotify which track `song` is. It hears about a new song a moment after the laptop does."""
    for _ in range(4):
        try:
            item = (_call("GET", "/me/player/currently-playing") or {}).get("item")
            if item and item["name"].casefold() == song.casefold():
                uris = {item["uri"], (item.get("linked_from") or item)["uri"]}  # another edition of the same track
                liked = _call("GET", "/me/library/contains?uris=" + urllib.parse.quote(item["uri"]))[0]
                if _now["asked"][0] == key:
                    _now.update(key=key, uris=uris, liked=liked)
                return
        except (OSError, KeyError, TypeError, ValueError):
            pass
        time.sleep(1.5)
        if _now["asked"][0] != key:
            return  # skipped on; the next search is already running


def saved_in(key, song, playing):
    """The ids of the lists that hold the song; `key` stands for the song. Empty until Spotify has answered."""
    if not _lists["found"]:
        return []
    if _now["key"] != key:
        if _now["asked"] != (key, playing):  # Spotify does not know a song that is paused for long: ask when it plays
            _now["asked"] = (key, playing)
            threading.Thread(target=_read_now, args=(key, song), daemon=True).start()
        return []
    return [p["id"] for p in _lists["found"]
            if (_now["liked"] if p["id"] == LIKED else _songs.get(p["id"], ("", set()))[1] & _now["uris"])]


def _read_cover(list_id, images):
    """Keeps the smallest picture of a playlist; asks again only when its address changed."""
    url = images[-1]["url"] if images else ""
    if not url.startswith("https://"):
        _covers.pop(list_id, None)
    elif _covers.get(list_id, ("",))[0] != url:
        try:
            with urllib.request.urlopen(url, timeout=10) as r:
                _covers[list_id] = (url, r.read(5_000_000))
        except OSError:
            pass  # the next reading tries again


def cover(list_id):
    """The picture of a playlist as Spotify sent it, or None."""
    return _covers.get(list_id, (None, None))[1]


def lists():
    """Where a song can go: [{id, name}], None when not signed in. Reads anew in the background."""
    if time.time() - _lists["at"] > KEEP and _saved().get("refresh_token"):
        _lists["at"] = time.time()
        threading.Thread(target=_read_lists, daemon=True).start()
    return _lists["found"]


def refresh():
    """Reads the playlists again, so one that was deleted in Spotify goes away."""
    _lists["at"] = 0.0
    lists()


def add(list_id, song):
    """Adds the playing track when its name is `song`, once per playlist. Returns what to tell the user."""
    target = next((p for p in _lists["found"] or [] if p["id"] == list_id), None)
    if target is None:
        return "Playlist not found"
    try:
        now = _call("GET", "/me/player/currently-playing")
        item = now and now.get("item")
        if not item:
            return "Not added: play the song first"
        if item["name"].casefold() != song.casefold():  # skipped on, or another device plays
            return "Not added: the song changed"
        uri = item["uri"]
        if list_id == LIKED:
            query = "?uris=" + urllib.parse.quote(uri)
            if _call("GET", "/me/library/contains" + query)[0]:
                return "Already in Liked Songs"
            _call("PUT", "/me/library" + query)
            if uri in _now["uris"]:
                _now["liked"] = True
        else:
            path = "/playlists/%s/items" % list_id
            with _songs_lock:
                if any((entry.get("item") or {}).get("uri") == uri for entry in _pages(path, 100)):
                    return "Already in " + target["name"]
                snapshot = _call("POST", path, {"uris": [uri]})["snapshot_id"]
                if list_id in _songs:
                    _songs[list_id] = (snapshot, _songs[list_id][1] | {uri})
        return "Added to " + target["name"]
    except urllib.error.HTTPError as e:
        return "Not added: Spotify error %d" % e.code
    except (OSError, KeyError, TypeError, ValueError):
        return "Not added: no connection to Spotify"


def _laptop():
    """The id of the Spotify app on this laptop, None while it is not running."""
    devices = [d for d in _call("GET", "/me/player/devices")["devices"] if d["type"] == "Computer"]
    name = os.environ.get("COMPUTERNAME", "").casefold()
    devices.sort(key=lambda d: d["name"].casefold() != name)
    return devices[0]["id"] if devices else None


def play(list_id, shuffle, open_app):
    """Plays a playlist on the laptop, in order or shuffled. open_app() starts Spotify when it is not
    running. Returns "" or what went wrong."""
    if not any(p["id"] == list_id for p in _lists["found"] or []):
        return "Playlist not found"
    try:
        device = _laptop()
        if device is None:
            open_app()
            for _ in range(20):
                time.sleep(1)
                device = _laptop()
                if device:
                    break
            else:
                return "Spotify did not start"
        if list_id == LIKED:
            body = {"context_uri": "spotify:user:%s:collection" % _call("GET", "/me")["id"]}
            count = _call("GET", "/me/tracks?limit=1")["total"]
        else:
            body = {"context_uri": "spotify:playlist:" + list_id}
            count = len(_songs.get(list_id, ("", ()))[1])
        if shuffle and count:  # shuffle by itself still starts with the first song
            body["offset"] = {"position": random.randrange(count)}
        _call("PUT", "/me/player/play?device_id=" + device, body)
        _call("PUT", "/me/player/shuffle?state=%s&device_id=%s" % ("true" if shuffle else "false", device))
        return ""
    except urllib.error.HTTPError as e:
        return "Sign in again on the laptop" if e.code == 401 else "Not played: Spotify error %d" % e.code
    except (OSError, KeyError, TypeError, ValueError):
        return "Not played: no connection to Spotify"


if __name__ == "__main__":
    # Self-check against a made-up Spotify: nothing is sent.
    calls = []

    def _call(method, path, body=None):
        calls.append((method, path, body))
        if path == "/me/player/devices":
            return {"devices": [{"id": "phone", "type": "Smartphone", "name": "x"}, {"id": "pc", "type": "Computer", "name": "x"}]}
        if path.startswith("/me/tracks"):
            return {"total": 1}
        if path.startswith("/me/player"):
            return {"item": {"name": "Song", "uri": "spotify:track:1"}}
        if path.startswith("/me/library"):
            return [False]
        if path.startswith("/me/playlists"):
            return {"total": 2, "items": [{"id": "a", "snapshot_id": "1", "name": "Mine", "owner": {"id": "me"}, "collaborative": False},
                                          {"id": "b", "name": "Theirs", "owner": {"id": "x"}, "collaborative": False}]}
        if path == "/me":
            return {"id": "me"}
        if method == "POST":
            return {"snapshot_id": "2"}
        if method == "GET":  # 160 entries: the track is on the second page of playlist "full"
            second = "offset=100" in path
            return {"total": 160, "items": [{"item": {"uri": "spotify:track:1" if second and "full" in path else "x"}}, {"item": None}]}

    first = []
    _read_cover = lambda *a: first.append(_lists["found"])
    _read_lists()
    assert first and first[0] == _lists["found"] and first[0] is not _lists["found"]
    assert [p["id"] for p in _lists["found"]] == [LIKED, "a"], _lists
    _saved = lambda: {"refresh_token": "x"}
    _lists.update(at=time.time(), found=[{"id": "deleted", "name": "Deleted"}])
    assert lists()[0]["id"] == "deleted"
    refresh()
    time.sleep(.5)  # it reads in a thread
    assert [p["id"] for p in lists()] == [LIKED, "a"], _lists
    assert saved_in("k", "song", True) == []  # not known yet
    time.sleep(.5)
    assert saved_in("k", "song", True) == []  # known, in no list
    _lists["found"].append({"id": "full", "name": "Full"})
    _read_songs([{"id": "full", "snapshot_id": "1"}])
    assert saved_in("k", "song", True) == ["full"]
    assert add("a", "song") == "Added to Mine" and calls[-1] == ("POST", "/playlists/a/items", {"uris": ["spotify:track:1"]})
    assert add(LIKED, "Song") == "Added to Liked Songs" and calls[-1][0] == "PUT"
    assert saved_in("k", "song", True) == [LIKED, "a", "full"]  # ticked at once after adding
    assert play("a", False, None) == "" and calls[-2:] == [
        ("PUT", "/me/player/play?device_id=pc", {"context_uri": "spotify:playlist:a"}),
        ("PUT", "/me/player/shuffle?state=false&device_id=pc", None)], calls[-2:]
    assert play(LIKED, True, None) == "" and calls[-2][2] == {"context_uri": "spotify:user:me:collection", "offset": {"position": 0}}
    assert play("b", True, None) == "Playlist not found"
    assert add("full", "Song") == "Already in Full" and calls[-1][0] == "GET"
    assert add("a", "Other") == "Not added: the song changed" and calls[-1][0] == "GET"
    assert add("b", "Song") == "Playlist not found"
    assert login_url("x y") is None and "code_challenge=" in login_url("0" * 32)
    assert not finish_login("code", "made-up state")
    print("ok")
