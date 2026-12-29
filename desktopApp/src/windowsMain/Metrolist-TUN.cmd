@echo off
setlocal EnableDelayedExpansion
set "JAVA_TOOL_OPTIONS=!JAVA_TOOL_OPTIONS! -Djava.net.preferIPv4Stack=true -Djdk.tls.namedGroups=x25519,secp256r1,secp384r1"
setlocal DisableDelayedExpansion
start "" "%~dp0Metrolist.exe"
