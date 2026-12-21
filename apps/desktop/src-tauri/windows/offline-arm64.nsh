; Tauri's WebView2 section runs in skip mode for this offline package.
; Keep the normal migration hooks and use the native installer staged at build time.
!define OMMESH_ARM64_RUNTIME "${__FILEDIR__}\..\target\MicrosoftEdgeWebView2RuntimeInstallerARM64.exe"
!include "${__FILEDIR__}\hooks.nsh"

!macro OMMESH_ARM64_WEBVIEW2
  !if "${ARCH}" != "arm64"
    !error "The ARM64 offline configuration requires an ARM64 target"
  !endif
  ${If} $UpdateMode <> 1
    ReadRegStr $R6 HKLM "SOFTWARE\WOW6432Node\Microsoft\EdgeUpdate\Clients\${WEBVIEW2APPGUID}" "pv"
    ${If} $R6 == ""
    ${OrIf} $R6 == "0.0.0.0"
      ReadRegStr $R6 HKCU "SOFTWARE\Microsoft\EdgeUpdate\Clients\${WEBVIEW2APPGUID}" "pv"
    ${EndIf}
    ${If} $R6 == ""
    ${OrIf} $R6 == "0.0.0.0"
      InitPluginsDir
      File "/oname=$PLUGINSDIR\MicrosoftEdgeWebView2RuntimeInstallerARM64.exe" "${OMMESH_ARM64_RUNTIME}"
      DetailPrint "$(installingWebview2)"
      ClearErrors
      ExecWait '"$PLUGINSDIR\MicrosoftEdgeWebView2RuntimeInstallerARM64.exe" /silent /install' $R6
      ${If} ${Errors}
      ${OrIf} $R6 != 0
        Abort "$(webview2AbortError)"
      ${EndIf}
    ${EndIf}
  ${EndIf}
!macroend
