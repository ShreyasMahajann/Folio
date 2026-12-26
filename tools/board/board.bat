@echo off
rem Starts the tablet board server with an icon in the notification area; right-click it to exit.
rem Books come from D:\Books unless BOARD_BOOKS is set.
cd /d "%~dp0"
start "" /b pythonw.exe server.py
