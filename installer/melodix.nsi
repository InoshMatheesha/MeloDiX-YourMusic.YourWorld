; Melodix installer. Build it with scripts\build-release.ps1.
; /S installs quietly, /R starts Melodix afterwards.
Unicode true
SetCompressor /SOLID lzma
RequestExecutionLevel user

!include MUI2.nsh
!include LogicLib.nsh
!include FileFunc.nsh
!include Win\COM.nsh
!include Win\Propkey.nsh

!ifndef VERSION | EXE | OUT
  !error "VERSION, EXE and OUT must be given"
!endif
; NAME lets a test build live beside the real app.
!ifndef NAME
  !define NAME "Melodix"
!endif

!define APPID "io.github.inoshmatheesha.moodex"
!define UNKEY "Software\Microsoft\Windows\CurrentVersion\Uninstall\${NAME}"
!define APPKEY "Software\github\${NAME}"
!define RUNKEY "Software\Microsoft\Windows\CurrentVersion\Run"
!define SITE "https://github.com/InoshMatheesha/MeloDiX-YourMusic.YourWorld"

Name "${NAME}"
OutFile "${OUT}"
InstallDir "$LOCALAPPDATA\${NAME}"
InstallDirRegKey HKCU "${APPKEY}" ""
BrandingText "Melodix ${VERSION}"
ShowInstDetails nevershow
ShowUninstDetails nevershow

VIProductVersion "${VERSION}.0"
VIAddVersionKey "ProductName" "Melodix"
VIAddVersionKey "ProductVersion" "${VERSION}"
VIAddVersionKey "FileVersion" "${VERSION}"
VIAddVersionKey "FileDescription" "Melodix Setup"
VIAddVersionKey "CompanyName" "MoOdY69"
VIAddVersionKey "LegalCopyright" "MIT License"

!define MUI_ICON "${__FILEDIR__}\..\assets\icon.ico"
!define MUI_UNICON "${__FILEDIR__}\..\assets\icon.ico"
!define MUI_FINISHPAGE_RUN "$INSTDIR\melodix.exe"
!insertmacro MUI_PAGE_WELCOME
!insertmacro MUI_PAGE_DIRECTORY
!insertmacro MUI_PAGE_INSTFILES
!insertmacro MUI_PAGE_FINISH
!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES
!insertmacro MUI_LANGUAGE "English"

; The uninstaller and the setup file are signed as they are written.
!ifdef SIGN
  !uninstfinalize 'powershell.exe -NoProfile -ExecutionPolicy Bypass -File "${SIGN}" "%1"' = 0
  !finalize 'powershell.exe -NoProfile -ExecutionPolicy Bypass -File "${SIGN}" "%1"' = 0
!endif

!macro WAIT un
; Opens Melodix after a quiet update, also when the update could not be done.
Function ${un}Reopen
  ${If} ${Silent}
    ${GetParameters} $0
    ClearErrors
    ${GetOptions} $0 "/R" $1
    ${IfNot} ${Errors}
      Exec '"$INSTDIR\melodix.exe"'
    ${EndIf}
  ${EndIf}
FunctionEnd

; Waits for the running app to let go of its file; $0 is 1 when it did.
Function ${un}WaitForApp
  StrCpy $1 0
  again:
    StrCpy $0 1
    IfFileExists "$INSTDIR\melodix.exe" 0 done
    ClearErrors
    FileOpen $2 "$INSTDIR\melodix.exe" a
    IfErrors locked
    FileClose $2
    Goto done
  locked:
    StrCpy $0 0
    ${If} $1 == $3
      Goto done
    ${EndIf}
    IntOp $1 $1 + 1
    Sleep 250
    Goto again
  done:
FunctionEnd

Function ${un}FreeApp
  StrCpy $3 8
  ${If} ${Silent}
    StrCpy $3 80
  ${EndIf}
  Call ${un}WaitForApp
  ${If} $0 == 0
    ${If} ${Silent}
      Call ${un}Reopen
      SetErrorLevel 2
      Quit
    ${EndIf}
    MessageBox MB_OKCANCEL|MB_ICONEXCLAMATION "Melodix is running. Press OK to close it and go on." IDOK +2
    Abort "Melodix is still running"
    nsExec::Exec 'taskkill /F /T /IM melodix.exe'
    Pop $0
    StrCpy $3 40
    Call ${un}WaitForApp
    ${If} $0 == 0
      MessageBox MB_OK|MB_ICONSTOP "Melodix could not be closed. Close it and try again."
      Abort "Melodix is still running"
    ${EndIf}
  ${EndIf}
FunctionEnd
!macroend
!insertmacro WAIT ""
!insertmacro WAIT "un."

; Windows groups the taskbar button and shows notifications by this id.
!macro SHORTCUT file
  CreateShortcut "${file}" "$INSTDIR\melodix.exe"
  !insertmacro ComHlpr_CreateInProcInstance ${CLSID_ShellLink} ${IID_IShellLink} r0 ""
  ${If} $0 P<> 0
    ${IUnknown::QueryInterface} $0 '("${IID_IPersistFile}",.r1)'
    ${If} $1 P<> 0
      ${IPersistFile::Load} $1 '("${file}", ${STGM_READWRITE})'
      ${IUnknown::QueryInterface} $0 '("${IID_IPropertyStore}",.r2)'
      ${If} $2 P<> 0
        System::Call 'Oleaut32::SysAllocString(w "${APPID}") i.r3'
        System::Call '*${SYSSTRUCT_PROPERTYKEY}(${PKEY_AppUserModel_ID})p.r4'
        System::Call '*${SYSSTRUCT_PROPVARIANT}(${VT_BSTR},,&i4 $3)p.r5'
        ${IPropertyStore::SetValue} $2 '($4,$5)'
        System::Call 'Oleaut32::SysFreeString($3)'
        System::Free $4
        System::Free $5
        ${IPropertyStore::Commit} $2 ""
        ${IUnknown::Release} $2 ""
        ${IPersistFile::Save} $1 '("${file}",1)'
      ${EndIf}
      ${IUnknown::Release} $1 ""
    ${EndIf}
    ${IUnknown::Release} $0 ""
  ${EndIf}
!macroend

Section "Melodix"
  Call FreeApp
  SetOutPath "$INSTDIR"
  File "/oname=melodix.exe" "${EXE}"

  ; Parts of the 2.x versions that are no longer used.
  Delete "$INSTDIR\WebView2Loader.dll"
  ${If} ${FileExists} "$INSTDIR\sidecar\*.*"
    StrCpy $1 0
    ${Do}
      RMDir /r "$INSTDIR\sidecar"
      ${IfNot} ${FileExists} "$INSTDIR\sidecar\*.*"
        ${ExitDo}
      ${EndIf}
      IntOp $1 $1 + 1
      Sleep 250
    ${LoopUntil} $1 >= 40
  ${EndIf}

  ; A desktop shortcut the user removed is not put back by an update.
  ReadRegStr $9 HKCU "${UNKEY}" "DisplayVersion"
  !insertmacro SHORTCUT "$SMPROGRAMS\${NAME}.lnk"
  ${If} $9 == ""
  ${OrIf} ${FileExists} "$DESKTOP\${NAME}.lnk"
    !insertmacro SHORTCUT "$DESKTOP\${NAME}.lnk"
  ${EndIf}

  WriteUninstaller "$INSTDIR\uninstall.exe"
  WriteRegStr HKCU "${APPKEY}" "" "$INSTDIR"
  WriteRegStr HKCU "${UNKEY}" "DisplayName" "${NAME}"
  WriteRegStr HKCU "${UNKEY}" "DisplayVersion" "${VERSION}"
  WriteRegStr HKCU "${UNKEY}" "DisplayIcon" "$\"$INSTDIR\melodix.exe$\""
  WriteRegStr HKCU "${UNKEY}" "Publisher" "MoOdY69"
  WriteRegStr HKCU "${UNKEY}" "URLInfoAbout" "${SITE}"
  WriteRegStr HKCU "${UNKEY}" "InstallLocation" "$\"$INSTDIR$\""
  WriteRegStr HKCU "${UNKEY}" "UninstallString" "$\"$INSTDIR\uninstall.exe$\""
  WriteRegStr HKCU "${UNKEY}" "QuietUninstallString" "$\"$INSTDIR\uninstall.exe$\" /S"
  WriteRegStr HKCU "${UNKEY}" "MainBinaryName" "melodix.exe"
  WriteRegDWORD HKCU "${UNKEY}" "NoModify" 1
  WriteRegDWORD HKCU "${UNKEY}" "NoRepair" 1
  SectionGetSize 0 $0
  WriteRegDWORD HKCU "${UNKEY}" "EstimatedSize" $0
SectionEnd

Function .onInstSuccess
  Call Reopen
FunctionEnd

; Music, playlists and settings stay in their folders.
Section "Uninstall"
  Call un.FreeApp
  Delete "$INSTDIR\melodix.exe"
  Delete "$INSTDIR\uninstall.exe"
  Delete "$INSTDIR\WebView2Loader.dll"
  RMDir /r "$INSTDIR\sidecar"
  RMDir "$INSTDIR"
  Delete "$SMPROGRAMS\${NAME}.lnk"
  Delete "$DESKTOP\${NAME}.lnk"
  DeleteRegKey HKCU "${UNKEY}"
  DeleteRegKey HKCU "${APPKEY}"
  DeleteRegKey /ifempty HKCU "Software\github"
  !ifndef TEST
    DeleteRegValue HKCU "${RUNKEY}" "MelodixTauri"
  !endif
SectionEnd
