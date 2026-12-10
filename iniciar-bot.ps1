# Arranca CheapGasofaBot desde el JAR compilado (target/cheapgasofabot.jar).
#
# Se ejecuta desde la raíz del proyecto para que descarga.json y .telegram-token se resuelvan ahí.
# jdk.net.unixdomain.tmpdir apunta a una ruta corta: en algunos equipos Windows la carpeta temporal
# usa un nombre corto (p. ej. C:\Users\NOMBRE~1\...) y Java no puede abrir su conexión interna,
# lo que impide crear el cliente HTTP ("Unable to establish loopback connection").
Set-Location $PSScriptRoot
$jar = Join-Path $PSScriptRoot 'target\cheapgasofabot.jar'
if (-not (Test-Path $jar)) {
    Write-Error 'No existe target\cheapgasofabot.jar. Compílalo antes (ver EJECUCION.md).'
    exit 1
}
$java = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin\java.exe' } else { 'java' }
& $java "-Djdk.net.unixdomain.tmpdir=$(Join-Path $PSScriptRoot 'target')" -jar $jar
