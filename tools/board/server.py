"""Serves the tablet board: clock, notes, launch tiles, Chrome profiles and a list of PDFs.

Standard library only; Pillow is used for sharp icons when it is installed. Start with:
    python tools/board/server.py
The tablet shows it in the Board screen of Folio Lite, in one of two ways:
  - through the website, from any Wi-Fi: see relay.py. Used when the website's .env file is found.
  - from http://<this laptop>:8765/ on the local network. Used without the website, or with BOARD_LAN=1.
"""
import base64
import ctypes
import hashlib
import io
import json
import os
import subprocess
import sys
import threading
import time
import urllib.parse
import urllib.request
import uuid
import winreg
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer

import relay

try:
    from PIL import Image, ImageDraw, ImageFont
except ImportError:  # icons are then served as they are
    Image = None

HERE = os.path.dirname(os.path.abspath(__file__))
NOTES = os.path.join(HERE, "notes.md")
BOOKS = os.environ.get("BOARD_BOOKS", r"D:\Books")
PORT = int(os.environ.get("BOARD_PORT", "8765"))
STARTED = int(time.time())
WEBSITE_ENV = os.environ.get("BOARD_WEBSITE_ENV", os.path.join(HERE, "..", "..", "..", "Website", ".env"))
DISC = 96  # the Spotify logo that turns in the player
COVER = 192  # the cover of the song: sharp on the website too
ICON = 56  # pixels, drawn 1:1 on the tablet (board.html shows them at 56 CSS px)
FONT = r"C:\Windows\Fonts\arialbd.ttf"
VSCODE = os.path.join(os.environ.get("LOCALAPPDATA", ""), r"Programs\Microsoft VS Code\Code.exe")
CHROME = r"C:\Program Files\Google\Chrome\Application\chrome.exe"
CHROME_DATA = os.path.join(os.environ.get("LOCALAPPDATA", ""), r"Google\Chrome\User Data")

# Tiles in the bottom bar. "open" is a file or URI the laptop starts, "run" a command line,
# "title" a word in the window title to look for when the program reuses a window it already has.
TILES = [
    # Gmail opens nothing by itself: the page holds it like a Ctrl key, and the next profile tapped
    # opens Gmail in that Chrome profile.
    {"id": "gmail", "name": "Gmail"},
    {"id": "notes", "name": "Notes", "run": [VSCODE, NOTES], "title": "notes.md"},
    # Not a tile on the page: the Spotify panel under the notes opens it.
    {"id": "spotify", "name": "Spotify", "open": "spotify:", "title": "Spotify"},
]

user32 = ctypes.windll.user32
kernel32 = ctypes.windll.kernel32


# --- bringing a window to the front -------------------------------------------------------------

def to_front(hwnd):
    """Puts hwnd in front. A background process may not take the foreground, so this borrows the
    input queue of the current foreground thread; if that fails, minimising and restoring the
    window does it. No key is pressed, so no app menu opens."""
    user32.ShowWindow(hwnd, 9)  # SW_RESTORE, in case it is minimised
    fg_thread = user32.GetWindowThreadProcessId(user32.GetForegroundWindow(), None)
    me = kernel32.GetCurrentThreadId()
    user32.AttachThreadInput(me, fg_thread, True)
    user32.BringWindowToTop(hwnd)
    user32.SetForegroundWindow(hwnd)
    user32.AttachThreadInput(me, fg_thread, False)
    if user32.GetForegroundWindow() != hwnd:
        user32.ShowWindow(hwnd, 6)  # SW_MINIMIZE
        user32.ShowWindow(hwnd, 9)


ENUM = ctypes.WINFUNCTYPE(ctypes.c_bool, ctypes.c_void_p, ctypes.c_void_p)


def windows():
    """Visible top-level windows with a title: {hwnd: title}."""
    found = {}

    def each(hwnd, _):
        if user32.IsWindowVisible(hwnd):
            n = user32.GetWindowTextLengthW(hwnd)
            if n:
                buf = ctypes.create_unicode_buffer(n + 1)
                user32.GetWindowTextW(hwnd, buf, n + 1)
                found[hwnd] = buf.value
        return True

    user32.EnumWindows(ENUM(each), 0)
    return found


def bring_front(before, title):
    """Waits for a new window (or one whose title has `title`) and puts it in front. Runs in a thread."""
    for _ in range(40):
        time.sleep(0.25)
        now = windows()
        new = [h for h in now if h not in before]
        named = [h for h, t in now.items() if title and title.lower() in t.lower()]
        for hwnd in new + named:
            to_front(hwnd)
            return
    # Nothing new appeared: the program probably focused a window it already had.


def launch(action, title=None):
    before = windows()
    action()
    threading.Thread(target=bring_front, args=(before, title), daemon=True).start()


# --- laptop state ---------------------------------------------------------------------------------

_profiles = (0, [])


def chrome_profiles():
    """Chrome's profiles from its Local State file: [{dir, name}], read at most once a minute."""
    global _profiles
    if time.time() - _profiles[0] < 60:
        return _profiles[1]
    found = []
    try:
        cache = json.load(open(os.path.join(CHROME_DATA, "Local State"), encoding="utf-8"))["profile"]["info_cache"]
        for d, p in cache.items():
            found.append({"dir": d, "name": p.get("name") or d})
    except (OSError, KeyError, ValueError):
        pass
    found.sort(key=lambda p: p["name"].lower())
    _profiles = (time.time(), found)
    return found


def spotify_logo():
    """The logo file of the installed Spotify app, found through the package registry. Nothing is copied."""
    root = r"Software\Classes\Local Settings\Software\Microsoft\Windows\CurrentVersion\AppModel\Repository\Packages"
    try:
        with winreg.OpenKey(winreg.HKEY_CURRENT_USER, root) as packages:
            for i in range(winreg.QueryInfoKey(packages)[0]):
                name = winreg.EnumKey(packages, i)
                if not name.startswith("SpotifyAB.SpotifyMusic_"):
                    continue
                with winreg.OpenKey(packages, name) as key:
                    folder = winreg.QueryValueEx(key, "PackageRootFolder")[0]
                path = os.path.join(folder, "Assets", "Square44x44Logo.targetsize-256_altform-unplated.png")
                if os.path.isfile(path):
                    return path
    except OSError:
        pass
    return None


SPOTIFY_LOGO = spotify_logo()


# --- icons ----------------------------------------------------------------------------------------

_icons = {}


def icon(name):
    """PNG bytes for a tile or a Chrome profile, ICON pixels square, made once and kept."""
    if name in _icons:
        return _icons[name]
    data = None
    if name.startswith("profile:"):
        path = os.path.join(CHROME_DATA, name[8:], "Google Profile Picture.png")
        data = resized(path) if os.path.isfile(path) else drawn("#5a4f44", name[8:9])
    elif name in ("spotify", "spotify-big"):
        size = DISC if name == "spotify-big" else ICON
        data = resized(SPOTIFY_LOGO, size) if SPOTIFY_LOGO else drawn("#1db954", "S", "#000000", size)
    elif name.startswith("ctl-"):
        data = glyph(name[4:])
    elif name == "gmail":
        logo = gmail_logo()
        data = on_white(logo) if logo else drawn("#ffffff", "M", "#ea4335")
    elif name == "notes":
        data = drawn("#f4ecd8", "md", "#3b2f2f")
    if data:
        _icons[name] = data
    return data


GMAIL_LOGO = os.path.join(HERE, "gmail.png")  # Google's logo, downloaded once, kept out of git


def gmail_logo():
    """Path of the Gmail logo, fetched from Google's static host the first time; None when offline."""
    if not os.path.isfile(GMAIL_LOGO):
        try:
            url = "https://www.gstatic.com/images/branding/product/2x/gmail_2020q4_48dp.png"
            data = urllib.request.urlopen(url, timeout=5).read()
        except OSError:
            return None
        with open(GMAIL_LOGO, "wb") as f:
            f.write(data)
    return GMAIL_LOGO


def on_white(path):
    """A logo with no background of its own, centred on a white disc like the app icon."""
    if Image is None:
        return open(path, "rb").read()
    big = ICON * 4
    im = Image.new("RGBA", (big, big), (0, 0, 0, 0))
    ImageDraw.Draw(im).ellipse([0, 0, big - 1, big - 1], fill="#ffffff")
    size = big * 5 // 8
    logo = Image.open(path).convert("RGBA").resize((size, size), Image.LANCZOS)
    im.alpha_composite(logo, ((big - size) // 2, (big - size) // 2))
    out = io.BytesIO()
    im.resize((ICON, ICON), Image.LANCZOS).save(out, "PNG")
    return out.getvalue()


def resized(path, size=ICON):
    if Image is None:
        return open(path, "rb").read()
    out = io.BytesIO()
    Image.open(path).convert("RGBA").resize((size, size), Image.LANCZOS).save(out, "PNG")
    return out.getvalue()


# Player buttons as polygons on a unit square: play, pause, previous and next track.
GLYPHS = {
    "play": [[(.3, .2), (.3, .8), (.8, .5)]],
    "pause": [[(.27, .22), (.43, .22), (.43, .78), (.27, .78)], [(.57, .22), (.73, .22), (.73, .78), (.57, .78)]],
    "next": [[(.22, .22), (.22, .78), (.62, .5)], [(.64, .22), (.76, .22), (.76, .78), (.64, .78)]],
    "prev": [[(.78, .22), (.78, .78), (.38, .5)], [(.24, .22), (.36, .22), (.36, .78), (.24, .78)]],
}


def glyph(kind, size=44):
    if Image is None or kind not in GLYPHS:
        return None
    big = size * 4
    im = Image.new("RGBA", (big, big), (0, 0, 0, 0))
    d = ImageDraw.Draw(im)
    for shape in GLYPHS[kind]:
        d.polygon([(x * big, y * big) for x, y in shape], fill="#f4ecd8")
    out = io.BytesIO()
    im.resize((size, size), Image.LANCZOS).save(out, "PNG")
    return out.getvalue()


def drawn(colour, text, text_colour="#ffffff", size=ICON):
    """A round tile with one or two letters, drawn at 4x and shrunk so the edges are smooth."""
    if Image is None:
        return None
    big = ICON * 4
    im = Image.new("RGBA", (big, big), (0, 0, 0, 0))
    d = ImageDraw.Draw(im)
    d.ellipse([0, 0, big - 1, big - 1], fill=colour)
    try:
        font = ImageFont.truetype(FONT, big // 2)
    except OSError:
        font = ImageFont.load_default()
    left, top, right, bottom = d.textbbox((0, 0), text, font=font)
    d.text(((big - right - left) / 2, (big - bottom - top) / 2), text, font=font, fill=text_colour)
    out = io.BytesIO()
    im.resize((size, size), Image.LANCZOS).save(out, "PNG")
    return out.getvalue()


# --- Spotify and the volume -------------------------------------------------------------------------

_exe_names = {}


def exe_name(pid):
    """File name of a process's program, kept per process id."""
    if pid not in _exe_names:
        name = ""
        handle = kernel32.OpenProcess(0x1000, False, pid)  # PROCESS_QUERY_LIMITED_INFORMATION
        if handle:
            buf = ctypes.create_unicode_buffer(512)
            n = ctypes.c_ulong(512)
            if kernel32.QueryFullProcessImageNameW(handle, 0, buf, ctypes.byref(n)):
                name = os.path.basename(buf.value).lower()
            kernel32.CloseHandle(handle)
        _exe_names[pid] = name
    return _exe_names[pid]


def spotify_window():
    """(hwnd, title) of Spotify's main window, or (None, ""). Its title is "Spotify Premium" (or
    Free) while paused and "Artist - Song" while playing."""
    found = []

    def each(hwnd, _):
        cls = ctypes.create_unicode_buffer(64)
        user32.GetClassNameW(hwnd, cls, 64)
        if cls.value == "Chrome_WidgetWin_1":
            pid = ctypes.c_ulong()
            user32.GetWindowThreadProcessId(hwnd, ctypes.byref(pid))
            n = user32.GetWindowTextLengthW(hwnd)
            if n and exe_name(pid.value) == "spotify.exe":
                buf = ctypes.create_unicode_buffer(n + 1)
                user32.GetWindowTextW(hwnd, buf, n + 1)
                found.append((hwnd, buf.value))
                return False
        return True

    user32.EnumWindows(ENUM(each), 0)
    return found[0] if found else (None, "")


_last_track = ["", ""]  # song and artist, still shown while paused


def spotify_state():
    """None when Spotify is not running, else whether it plays and the last song seen."""
    hwnd, title = spotify_window()
    if not hwnd:
        return None
    playing = not title.startswith("Spotify")
    if playing:
        artist, _, song = title.partition(" - ")
        _last_track[:] = [song or artist, artist if song else ""]
    want_cover(_last_track[0])
    return {"playing": playing, "song": _last_track[0], "artist": _last_track[1], "cover": _cover["sig"]}


# Windows knows the cover of the song that plays (it shows it in the volume flyout). PowerShell can
# ask for it without another Python package. Prints the title, then the picture as base64.
COVER_SCRIPT = r"""
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.Encoding]::UTF8
Add-Type -AssemblyName System.Runtime.WindowsRuntime
$ext = [System.WindowsRuntimeSystemExtensions]
$asTask = ($ext.GetMethods() | Where-Object { $_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and
    $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1' })[0]
function Wait($operation, $type) {
    $task = $asTask.MakeGenericMethod($type).Invoke($null, @($operation))
    if (-not $task.Wait(5000)) { throw 'timeout' }
    $task.Result
}
[void][Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager, Windows.Media.Control, ContentType = WindowsRuntime]
[void][Windows.Storage.Streams.IInputStream, Windows.Storage.Streams, ContentType = WindowsRuntime]
[void][Windows.Storage.Streams.IRandomAccessStreamWithContentType, Windows.Storage.Streams, ContentType = WindowsRuntime]
$manager = Wait ([Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager]::RequestAsync()) ([Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager])
$session = $manager.GetSessions() | Where-Object { $_.SourceAppUserModelId -like '*Spotify*' } | Select-Object -First 1
if ($session) {
    $song = Wait ($session.TryGetMediaPropertiesAsync()) ([Windows.Media.Control.GlobalSystemMediaTransportControlsSessionMediaProperties])
    $song.Title
    if ($song.Thumbnail) {
        $stream = Wait ($song.Thumbnail.OpenReadAsync()) ([Windows.Storage.Streams.IRandomAccessStreamWithContentType])
        $memory = New-Object IO.MemoryStream
        $asStream = [IO.WindowsRuntimeStreamExtensions].GetMethod('AsStreamForRead', [Type[]]@([Windows.Storage.Streams.IInputStream]))
        $asStream.Invoke($null, @($stream)).CopyTo($memory)
        [Convert]::ToBase64String($memory.ToArray())
    }
}
"""
_cover = {"song": None, "sig": "", "jpeg": None}  # song: the one the last search was for


def want_cover(song):
    """Starts a search for the cover when the song is another one. The board shows it when it is there."""
    if _cover["song"] != song:
        _cover["song"] = song
        threading.Thread(target=find_cover, args=(song,), daemon=True).start()


def find_cover(song):
    """Until the right cover is there, the Spotify logo shows: no cover is better than the last song's."""
    _cover.update(sig="", jpeg=None)
    for _ in range(4):  # Windows hears about a new song a moment after the window title changes
        title, data = read_cover()
        if _cover["song"] != song:
            return  # skipped on; the next search is already running
        if title and not song:  # the server started while Spotify was paused
            _last_track[0] = _cover["song"] = song = title
        if data and title == song:
            _cover.update(sig=hashlib.md5(data).hexdigest()[:8], jpeg=data)
            return
        time.sleep(1)


def read_cover():
    """(title, JPEG) of the song that Spotify plays now; the JPEG is None when there is none."""
    code = base64.b64encode(COVER_SCRIPT.encode("utf-16-le")).decode()
    try:
        out = subprocess.run(["powershell.exe", "-NoProfile", "-NonInteractive", "-EncodedCommand", code],
                             capture_output=True, stdin=subprocess.DEVNULL, timeout=20,
                             creationflags=subprocess.CREATE_NO_WINDOW).stdout.decode("utf-8", "replace")
        lines = out.lstrip("\ufeff").splitlines()
        if len(lines) < 2:
            return (lines[0] if lines else ""), None
        if Image is None:
            return lines[0], None
        image = Image.open(io.BytesIO(base64.b64decode(lines[1]))).convert("RGB")
        image.thumbnail((COVER, COVER))
        jpeg = io.BytesIO()
        image.save(jpeg, "JPEG", quality=85)
        return lines[0], jpeg.getvalue()
    except (OSError, ValueError, subprocess.SubprocessError):
        return "", None


APPCOMMANDS = {"playpause": 14, "next": 11, "prev": 12}


def spotify_command(cmd):
    """Sends a media command to Spotify's own window, so no other player picks it up."""
    hwnd, _ = spotify_window()
    if hwnd:
        user32.PostMessageW(hwnd, 0x319, hwnd, APPCOMMANDS[cmd] << 16)  # WM_APPCOMMAND
    return bool(hwnd)


class GUID(ctypes.Structure):
    _fields_ = [("data", ctypes.c_ubyte * 16)]


def _guid(text):
    return GUID.from_buffer_copy(uuid.UUID(text).bytes_le)


CLSID_ENUMERATOR = _guid("BCDE0395-E52F-467C-8E3D-C4579291692E")
IID_ENUMERATOR = _guid("A95664D2-9614-4F35-A746-DE8DB63617E6")
IID_ENDPOINT_VOLUME = _guid("5CDF2C82-841E-4546-9722-0CF74078229A")
ole32 = ctypes.oledll.ole32


def _com(obj, index, *args, types=()):
    """Calls method `index` of a COM object's vtable; a failed HRESULT raises OSError."""
    vtable = ctypes.cast(obj, ctypes.POINTER(ctypes.POINTER(ctypes.c_void_p)))[0]
    return ctypes.WINFUNCTYPE(ctypes.HRESULT, ctypes.c_void_p, *types)(vtable[index])(obj, *args)


def volume(level=None):
    """The laptop's master volume in percent, set to `level` first when given. None when there is
    no sound device. Core Audio through ctypes: IMMDeviceEnumerator, IMMDevice, IAudioEndpointVolume."""
    try:
        ole32.CoInitializeEx(None, 0)  # each server thread joins the multithreaded apartment
    except OSError:
        pass
    enum, dev, vol = ctypes.c_void_p(), ctypes.c_void_p(), ctypes.c_void_p()
    try:
        ole32.CoCreateInstance(ctypes.byref(CLSID_ENUMERATOR), None, 1, ctypes.byref(IID_ENUMERATOR), ctypes.byref(enum))
        _com(enum, 4, 0, 1, ctypes.byref(dev), types=(ctypes.c_int, ctypes.c_int, ctypes.c_void_p))  # speakers, multimedia
        _com(dev, 3, ctypes.byref(IID_ENDPOINT_VOLUME), 23, None, ctypes.byref(vol),
             types=(ctypes.c_void_p, ctypes.c_ulong, ctypes.c_void_p, ctypes.c_void_p))
        if level is not None:
            _com(vol, 7, ctypes.c_float(max(0, min(100, level)) / 100), None, types=(ctypes.c_float, ctypes.c_void_p))
        now = ctypes.c_float()
        _com(vol, 9, ctypes.byref(now), types=(ctypes.c_void_p,))
        return round(now.value * 100)
    except OSError:
        return None
    finally:
        for obj in (vol, dev, enum):
            if obj.value:
                _com(obj, 2)  # Release


# --- HTTP -----------------------------------------------------------------------------------------

def state():
    """What the board shows. No laptop stats: they cost space on the tablet and work on both sides."""
    try:
        notes = open(NOTES, encoding="utf-8").read()
    except OSError:
        notes = "Write notes in tools/board/notes.md"
    books = sorted(f for f in os.listdir(BOOKS) if f.lower().endswith(".pdf")) if os.path.isdir(BOOKS) else []
    spotify = spotify_state()
    return {
        "notes": notes,
        "books": books,
        "tiles": [{"id": t["id"], "name": t["name"]} for t in TILES if t["id"] != "spotify"],
        "spotify": spotify,
        "volume": volume() if spotify else None,
        "profiles": chrome_profiles(),
        "v": STARTED,  # icon URLs carry this, so a new server run beats the tablet's image cache
    }


def changed_state(since, wait=50):
    """Long poll: holds the request until the state differs from `since` (a signature the page got
    last time) or `wait` seconds pass. The tablet then sleeps between changes instead of polling."""
    for _ in range(wait):
        s = state()
        s["sig"] = hashlib.md5(json.dumps(s, sort_keys=True).encode("utf-8")).hexdigest()[:12]
        if s["sig"] != since:
            break
        time.sleep(1)
    s["now"] = int(time.time() * 1000)  # the page shows the laptop's time, whatever the tablet's clock says
    return s


def act(path, query):
    """Does what a tap on the board asks for. False for anything that is not on the board."""
    name = path.strip("/").split("/")[-1]
    if path.startswith("/chrome/"):
        profile = next((p for p in chrome_profiles() if p["dir"] == name), None)
        if profile is None:
            return False
        # A new window: with a URL, Chrome would add a tab to the profile's open window and leave
        # it behind other windows, where nothing here can find it to bring it forward.
        extra = ["--new-window", "https://mail.google.com/"] if query == "gmail" else []
        launch(lambda: subprocess.Popen([CHROME, "--profile-directory=" + name] + extra), profile["name"])
    elif path.startswith("/spotify/") and name in APPCOMMANDS:
        return spotify_command(name)
    elif path.startswith("/volume/") and name.isdigit():
        volume(int(name))
    elif path.startswith("/open/"):
        tile = next((t for t in TILES if t["id"] == name), None)
        if tile is None:
            return False
        if tile.get("run"):
            launch(lambda: subprocess.Popen(tile["run"]), tile.get("title"))
        elif tile.get("open"):
            launch(lambda: os.startfile(tile["open"]), tile.get("title"))
    else:
        return False
    return True


def board_files(s):
    """Everything the page loads besides the state, for the website."""
    yield "/", "text/html; charset=utf-8", open(os.path.join(HERE, "board.html"), "rb").read()
    names = ["spotify-big"] + ["ctl-" + g for g in GLYPHS]
    names += [t["id"] for t in s["tiles"]] + ["profile:" + p["dir"] for p in s["profiles"]]
    for name in names:
        data = icon(name)
        if data:
            yield "/icon/" + name, "image/png", data
    if _cover["jpeg"]:
        yield "/cover", "image/jpeg", _cover["jpeg"]


class Handler(SimpleHTTPRequestHandler):
    def __init__(self, *args, **kwargs):
        super().__init__(*args, directory=HERE, **kwargs)

    def do_GET(self):
        path = urllib.parse.unquote(self.path.split("?")[0])
        if path == "/":
            # Sent uncached, so a change to board.html shows on the tablet at the next load.
            return self.send_bytes(open(os.path.join(HERE, "board.html"), "rb").read(), "text/html; charset=utf-8")
        if path == "/api/state":
            query = urllib.parse.parse_qs(urllib.parse.urlparse(self.path).query)
            return self.send_json(changed_state(query.get("since", [""])[0]))
        if path == "/time":
            # For the tablet's boot script, in the form of toolbox `date -s`. Local time: the
            # tablet's toolbox ignores -u, and both machines are set to the same time zone.
            return self.send_bytes(time.strftime("%Y%m%d.%H%M%S\n").encode(), "text/plain")
        if path == "/cover":
            data = _cover["jpeg"]
            return self.send_bytes(data, "image/jpeg") if data else self.send_error(404)
        if path.startswith("/icon/"):
            data = icon(path[len("/icon/"):])
            return self.send_bytes(data, "image/png") if data else self.send_error(404)
        if path.startswith("/books/"):
            name = os.path.basename(path[len("/books/"):])
            full = os.path.join(BOOKS, name)
            if name and os.path.isfile(full):
                return self.send_file(full)
            return self.send_error(404)
        return self.send_error(404)

    def do_POST(self):
        url = urllib.parse.urlparse(self.path)
        path = urllib.parse.unquote(url.path)
        if not act(path, url.query):
            return self.send_error(404)
        self.send_json({"ok": path})

    def send_json(self, data):
        self.send_bytes(json.dumps(data).encode("utf-8"), "application/json")

    def send_bytes(self, body, kind):
        self.send_response(200)
        self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store" if kind != "image/png" else "max-age=3600")
        self.end_headers()
        self.wfile.write(body)

    def send_file(self, full):
        self.send_response(200)
        self.send_header("Content-Type", "application/pdf")
        self.send_header("Content-Length", str(os.path.getsize(full)))
        self.send_header("Content-Disposition", 'attachment; filename="%s"' % os.path.basename(full))
        self.end_headers()
        with open(full, "rb") as f:
            while chunk := f.read(65536):
                self.wfile.write(chunk)

    def log_message(self, fmt, *args):
        if sys.stdout is None:  # started with pythonw.exe: no console
            return
        sys.stdout.write("%s %s\n" % (time.strftime("%H:%M:%S"), fmt % args))
        sys.stdout.flush()


if __name__ == "__main__":
    if "--check" in sys.argv:
        # Self-check: the state, the long poll, every icon and the window list come out without error.
        state()
        time.sleep(6)  # the search for the cover ends, so it does not change the state below
        s = changed_state("", wait=1)
        assert s["notes"] and s["sig"] and abs(s["now"] / 1000 - time.time()) < 5, s
        t = time.time()
        assert changed_state(s["sig"], wait=2)["sig"] == s["sig"] and time.time() - t >= 2, "long poll did not wait"
        for t in TILES:
            assert icon(t["id"]), t
        for p in s["profiles"]:
            assert icon("profile:" + p["dir"]), p
        assert windows(), "no windows found"
        for g in GLYPHS:
            assert icon("ctl-" + g), g
        assert icon("spotify-big")
        if s["spotify"] and s["spotify"]["song"]:
            title, jpeg = read_cover()
            assert title and (jpeg is None or jpeg[:2] == b"\xff\xd8"), title
        assert len(list(board_files(s))) > len(GLYPHS)
        assert not act("/open/nothing", "") and not act("/chrome/../x", "") and not act("/else", "")
        v = volume()
        assert v is None or (0 <= v <= 100 and volume(v) == v), v  # setting the same level changes nothing
        print(json.dumps(s, indent=1))
        sys.exit()
    if sys.stdout is None:  # started with pythonw.exe: no console, and print would fail
        sys.stdout = open(os.devnull, "w")
    uri = relay.mongo_uri(WEBSITE_ENV)
    if uri:
        relay.start(uri, state, board_files, act)
    # With the website in use, nothing on the local network can reach this server.
    host = "0.0.0.0" if not uri or os.environ.get("BOARD_LAN") == "1" else "127.0.0.1"
    print("Board on http://%s:%d/  website %s  books from %s" % (host, PORT, "on" if uri else "off", BOOKS), flush=True)
    ThreadingHTTPServer((host, PORT), Handler).serve_forever()
