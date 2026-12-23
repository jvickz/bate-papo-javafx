@echo off
start "" "%~dp0runtime\bin\javaw.exe" -Dfile.encoding=UTF-8 -jar "%~dp0app\client-1.0.0.jar"
