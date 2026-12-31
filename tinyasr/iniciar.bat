@echo off
setlocal
cd /d "%~dp0"
title TinyASR
node setup.mjs && node server.mjs
if errorlevel 1 pause
