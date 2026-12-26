"""The board's icon in the notification area; right-click, Exit stops the server. Standard library only."""
import ctypes
import os
import time
from ctypes import wintypes as w

ICON_FILE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "board.ico")
CLASS = "TabletBoardTray"
WM_DESTROY, WM_RBUTTONUP, CLICK = 0x2, 0x205, 0x401  # CLICK is WM_USER + 1, sent by the icon
EXIT = 1

# Own instances: the argument types set here do not touch the ones server.py uses.
user32 = ctypes.WinDLL("user32", use_last_error=True)
shell32 = ctypes.WinDLL("shell32")
kernel32 = ctypes.WinDLL("kernel32", use_last_error=True)

WNDPROC = ctypes.WINFUNCTYPE(ctypes.c_ssize_t, w.HWND, w.UINT, w.WPARAM, w.LPARAM)


class WNDCLASS(ctypes.Structure):
    _fields_ = [("style", w.UINT), ("proc", WNDPROC), ("clsExtra", ctypes.c_int), ("wndExtra", ctypes.c_int),
                ("instance", w.HINSTANCE), ("icon", w.HICON), ("cursor", w.HANDLE), ("background", w.HBRUSH),
                ("menu", w.LPCWSTR), ("name", w.LPCWSTR)]


class NOTIFYICONDATA(ctypes.Structure):
    _fields_ = [("size", w.DWORD), ("hwnd", w.HWND), ("id", w.UINT), ("flags", w.UINT), ("message", w.UINT),
                ("icon", w.HICON), ("tip", w.WCHAR * 128), ("state", w.DWORD), ("stateMask", w.DWORD),
                ("info", w.WCHAR * 256), ("version", w.UINT), ("infoTitle", w.WCHAR * 64),
                ("infoFlags", w.DWORD), ("guid", ctypes.c_ubyte * 16), ("balloonIcon", w.HICON)]


for function, result, *args in [
    (kernel32.CreateMutexW, w.HANDLE, w.LPVOID, w.BOOL, w.LPCWSTR),
    (kernel32.CloseHandle, w.BOOL, w.HANDLE),
    (user32.DefWindowProcW, ctypes.c_ssize_t, w.HWND, w.UINT, w.WPARAM, w.LPARAM),
    (user32.CreateWindowExW, w.HWND, w.DWORD, w.LPCWSTR, w.LPCWSTR, w.DWORD, *[ctypes.c_int] * 4,
     w.HWND, w.HMENU, w.HINSTANCE, w.LPVOID),
    (user32.LoadImageW, w.HANDLE, w.HINSTANCE, w.LPCWSTR, w.UINT, ctypes.c_int, ctypes.c_int, w.UINT),
    (user32.CreatePopupMenu, w.HMENU),
    (user32.AppendMenuW, w.BOOL, w.HMENU, w.UINT, ctypes.c_size_t, w.LPCWSTR),
    (user32.TrackPopupMenu, w.BOOL, w.HMENU, w.UINT, *[ctypes.c_int] * 3, w.HWND, w.LPVOID),
    (user32.DestroyMenu, w.BOOL, w.HMENU),
    (user32.SetForegroundWindow, w.BOOL, w.HWND),
    (user32.DestroyWindow, w.BOOL, w.HWND),
    (shell32.Shell_NotifyIconW, w.BOOL, w.DWORD, ctypes.POINTER(NOTIFYICONDATA)),
]:
    function.restype, function.argtypes = result, args


def already_running():
    """True when another board has its icon up. Windows would let both listen on the same port."""
    for _ in range(20):  # one that was just told to exit gets 5 seconds to go
        mutex = kernel32.CreateMutexW(None, False, CLASS)
        if ctypes.get_last_error() != 183:  # ERROR_ALREADY_EXISTS
            return False  # the mutex is never closed: held until the process ends
        kernel32.CloseHandle(mutex)
        time.sleep(.25)
    return True


def run():
    """Shows the icon and returns when Exit is chosen."""
    taskbar_created = user32.RegisterWindowMessageW("TaskbarCreated")
    data = NOTIFYICONDATA(size=ctypes.sizeof(NOTIFYICONDATA), flags=7, message=CLICK, tip="Tablet board")
    data.icon = user32.LoadImageW(None, ICON_FILE, 1, 0, 0, 0x50)  # from a file, in the default size

    def proc(hwnd, msg, wparam, lparam):
        if msg == CLICK and lparam == WM_RBUTTONUP:
            menu, at = user32.CreatePopupMenu(), w.POINT()
            user32.AppendMenuW(menu, 0, EXIT, "Exit")
            user32.GetCursorPos(ctypes.byref(at))
            user32.SetForegroundWindow(hwnd)  # without this the menu stays open on a click elsewhere
            if user32.TrackPopupMenu(menu, 0x102, at.x, at.y, 0, hwnd, None) == EXIT:  # returns the choice
                user32.DestroyWindow(hwnd)
            user32.DestroyMenu(menu)
        elif msg == taskbar_created:  # Explorer restarted and lost the icon
            shell32.Shell_NotifyIconW(0, ctypes.byref(data))
        elif msg == WM_DESTROY:
            shell32.Shell_NotifyIconW(2, ctypes.byref(data))
            user32.PostQuitMessage(0)
        else:
            return user32.DefWindowProcW(hwnd, msg, wparam, lparam)
        return 0

    wc = WNDCLASS(proc=WNDPROC(proc), name=CLASS)
    user32.RegisterClassW(ctypes.byref(wc))
    data.hwnd = user32.CreateWindowExW(0, CLASS, "Tablet board", 0, 0, 0, 0, 0, None, None, None, None)
    if not data.hwnd:
        raise ctypes.WinError(ctypes.get_last_error())
    shell32.Shell_NotifyIconW(0, ctypes.byref(data))
    msg = w.MSG()
    while user32.GetMessageW(ctypes.byref(msg), None, 0, 0) > 0:
        user32.DispatchMessageW(ctypes.byref(msg))
