@echo off
rem Arranca CheapGasofaBot desde el JAR compilado (target\cheapgasofabot.jar).
rem Doble clic para iniciarlo. Para detenerlo, pulsa Ctrl+C o cierra esta ventana.
rem Usa el Java de JAVA_HOME si esta definido y, si no, el que haya en el PATH.
chcp 65001 >nul
title CheapGasofaBot
setlocal
rem Trabaja en la carpeta del proyecto, para usar descarga.json, electrolineras.xml.gz y .telegram-token de aqui.
cd /d "%~dp0"

if not exist "target\cheapgasofabot.jar" (
    echo No existe target\cheapgasofabot.jar. Compilalo antes: consulta EJECUCION.md.
    pause
    exit /b 1
)

set "JAVA=java"
if defined JAVA_HOME if exist "%JAVA_HOME%\bin\java.exe" set "JAVA=%JAVA_HOME%\bin\java.exe"

rem jdk.net.unixdomain.tmpdir evita el error "Unable to establish loopback connection" en algunos Windows.
"%JAVA%" -Djdk.net.unixdomain.tmpdir="%~dp0target" -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 -jar "target\cheapgasofabot.jar"

echo.
echo El bot se ha detenido. Pulsa una tecla para cerrar esta ventana.
pause >nul
