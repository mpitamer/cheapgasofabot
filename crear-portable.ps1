# Genera una versión portable de CheapGasofaBot para Windows de 64 bits:
#   dist\CheapGasofaBot-portable.zip
#
# El zip incluye un Java reducido (creado con jlink), el JAR con el token incluido, la última copia
# de precios y un lanzador. En el otro PC basta con descomprimirlo y ejecutar «Iniciar CheapGasofaBot.cmd»;
# no hace falta instalar Java.
#
# AVISO: el zip contiene el token del bot. dist\ está en .gitignore: no lo subas ni lo compartas.
#
# Requisitos en este equipo: un JDK (con jlink) de la misma versión o superior a la usada al compilar,
# y haber compilado antes el JAR con .telegram-token en la raíz (ver EJECUCION.md).
#
# Uso:  .\crear-portable.ps1  [-Jdk 'C:\ruta\al\jdk']

param([string]$Jdk)
$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot

# Busca un JDK con jlink: parámetro, JAVA_HOME o el más reciente en C:\Program Files\Java.
if (-not $Jdk) { $Jdk = $env:JAVA_HOME }
if (-not $Jdk -or -not (Test-Path (Join-Path $Jdk 'bin\jlink.exe'))) {
    $Jdk = Get-ChildItem 'C:\Program Files\Java' -Directory -Filter 'jdk-*' -ErrorAction SilentlyContinue |
        Where-Object { Test-Path (Join-Path $_.FullName 'bin\jlink.exe') } |
        Sort-Object Name -Descending | Select-Object -First 1 -ExpandProperty FullName
}
if (-not $Jdk) { throw 'No encuentro un JDK con jlink. Indícalo con -Jdk o con JAVA_HOME.' }
$jlink = Join-Path $Jdk 'bin\jlink.exe'

$jar = 'target\cheapgasofabot.jar'
if (-not (Test-Path $jar)) { throw "No existe $jar. Compílalo antes (ver EJECUCION.md)." }
Add-Type -AssemblyName System.IO.Compression.FileSystem
$contenido = [IO.Compression.ZipFile]::OpenRead((Resolve-Path $jar))
$conToken = $contenido.Entries.FullName -contains '.telegram-token'
$contenido.Dispose()
if (-not $conToken) { throw "El JAR no incluye el token. Crea .telegram-token en la raíz y vuelve a compilar." }

$dist = Join-Path $PSScriptRoot 'dist'
$carpeta = Join-Path $dist 'CheapGasofaBot-portable'
$zip = Join-Path $dist 'CheapGasofaBot-portable.zip'
if (Test-Path $carpeta) { Remove-Item $carpeta -Recurse -Force }
if (Test-Path $zip) { Remove-Item $zip -Force }
New-Item -ItemType Directory -Force $carpeta | Out-Null

# Java mínimo para el bot. Módulos calculados con jdeps, más:
#  - jdk.localedata: formato español (coma decimal en precios y distancias);
#  - java.logging y jdk.unsupported: los usan las librerías de registro, HTTP y JSON;
#  - java.xml: lectura del XML oficial de puntos de recarga.
Write-Host "Creando el Java reducido con $jlink ..."
& $jlink --add-modules 'java.base,java.desktop,java.net.http,java.sql,java.logging,java.xml,jdk.unsupported,jdk.localedata' `
    --include-locales 'es,en' --strip-debug --no-header-files --no-man-pages --compress zip-9 `
    --output (Join-Path $carpeta 'runtime')
if ($LASTEXITCODE -ne 0) { throw 'jlink ha fallado.' }

Copy-Item $jar $carpeta
# Una copia de precios permite responder desde el primer segundo, aunque el Ministerio no esté disponible.
if (Test-Path 'descarga.json') { Copy-Item 'descarga.json' $carpeta }
# Igual con los puntos de recarga, que se publican una vez al día.
if (Test-Path 'electrolineras.xml.gz') { Copy-Item 'electrolineras.xml.gz' $carpeta }

$lanzador = @'
@echo off
rem Arranca CheapGasofaBot con el Java incluido. Para detenerlo, pulsa Ctrl+C o cierra esta ventana.
chcp 65001 >nul
title CheapGasofaBot
cd /d "%~dp0"
if not exist "tmp" mkdir "tmp"
rem jdk.net.unixdomain.tmpdir evita el error "Unable to establish loopback connection" en algunos Windows.
"%~dp0runtime\bin\java.exe" -Xmx512m -Djdk.net.unixdomain.tmpdir="%~dp0tmp" -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 -jar "%~dp0cheapgasofabot.jar"
echo.
echo El bot se ha detenido. Pulsa una tecla para cerrar esta ventana.
pause >nul
'@
# Los .cmd deben usar saltos de línea de Windows y no llevar BOM.
[IO.File]::WriteAllText((Join-Path $carpeta 'Iniciar CheapGasofaBot.cmd'), ($lanzador -replace "`r?`n", "`r`n"), (New-Object Text.UTF8Encoding $false))

$leeme = @'
CheapGasofaBot · versión portable para Windows (64 bits)
=========================================================

CÓMO USARLO
1. Descomprime el zip en una carpeta con permiso de escritura y una ruta corta,
   por ejemplo C:\CheapGasofaBot o el Escritorio.
2. Haz doble clic en «Iniciar CheapGasofaBot.cmd».
3. Cuando aparezca «Bot iniciado», el bot ya responde en Telegram.
   No hace falta instalar Java: va incluido en la carpeta «runtime».

PARA DETENERLO
Pulsa Ctrl+C en la ventana o ciérrala.

IMPORTANTE
- Ejecuta el bot en un solo equipo a la vez. Si está en marcha en otro PC con el mismo
  token, Telegram dará un error de conflicto: detén primero el otro.
- Esta carpeta contiene el token del bot dentro de cheapgasofabot.jar. Quien tenga el zip
  puede controlar el bot: no lo compartas ni lo subas a Internet. Si se filtra, revoca el
  token en @BotFather (/revoke) y genera un zip nuevo.
- El equipo necesita acceso a Internet (Telegram, el servicio de precios del Ministerio y
  el Punto de Acceso Nacional para los puntos de recarga).
- descarga.json guarda la última copia de precios y electrolineras.xml.gz la de los puntos de
  recarga. Si una fuente no responde, el bot sigue usando su copia e indica su antigüedad.

ARRANCAR CON WINDOWS (opcional)
Pulsa Win+R, escribe shell:startup y crea allí un acceso directo a
«Iniciar CheapGasofaBot.cmd».

SI ALGO FALLA
- «Unable to establish loopback connection»: mueve la carpeta a una ruta más corta,
  por ejemplo C:\CheapGasofaBot.
- Un antivirus puede pedir permiso la primera vez para java.exe: permítelo.
'@
[IO.File]::WriteAllText((Join-Path $carpeta 'LEEME.txt'), ($leeme -replace "`r?`n", "`r`n"), (New-Object Text.UTF8Encoding $true))

Write-Host 'Comprimiendo...'
[IO.Compression.ZipFile]::CreateFromDirectory($carpeta, $zip, [IO.Compression.CompressionLevel]::Optimal, $true)
$mb = [math]::Round((Get-Item $zip).Length / 1MB, 1)
Write-Host "Listo: $zip ($mb MB)"
Write-Host 'AVISO: contiene el token del bot. No lo subas ni lo compartas.'
