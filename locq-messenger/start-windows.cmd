@echo off
cd /d "%~dp0"
set "PATH=%LOCALAPPDATA%\LocQ\erlang\bin;%PATH%"
start "" http://localhost:8080
erl -pa ebin -s locq_app start
