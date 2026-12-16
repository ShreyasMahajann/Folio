@echo off
rem Starts the tablet board server in the background (no window) and leaves it running.
rem Books come from D:\Books unless BOARD_BOOKS is set. A shortcut to this file sits in the
rem Startup folder, so the server comes up at login.
cd /d "%~dp0"
start "" /b pythonw.exe server.py
