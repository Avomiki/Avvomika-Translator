; Translator TS4 Avvomika: Windows installer (NSIS 3, builds on Linux or Windows).
; Installs per user (no administrator rights): %LOCALAPPDATA%\Programs\AVVOMIKA
; User data (%APPDATA%\AVVOMIKA: projects, backups, translation memory, keys) is never touched by install/uninstall
; unless the user ticks the checkbox in the uninstaller.
Unicode true
!include "MUI2.nsh"
!include "FileFunc.nsh"
!include "LogicLib.nsh"
!include "Sections.nsh"

!ifndef VERSION
  !define VERSION "1.0.0"
!endif
!ifndef SRC
  !define SRC "..\dist\AVVOMIKA-Windows-x64"
!endif
!ifndef OUTFILE
  !define OUTFILE "..\dist\AVVOMIKA-Setup-${VERSION}.exe"
!endif

!define APPNAME "Translator TS4 Avvomika"
!define UNKEY "Software\Microsoft\Windows\CurrentVersion\Uninstall\AVVOMIKA"
; shortcuts are named "Translator TS4"; the icon file name changed with the new icon, so Windows does not show a cached old picture
!define ICONFILE "translator-ts4.ico"
!define LNKNAME "Translator TS4"
!define SMDIR "$SMPROGRAMS\${LNKNAME}"
!define DESKLNK "$DESKTOP\${LNKNAME}.lnk"
; names used up to 1.0.3
!define OLD_SMDIR "$SMPROGRAMS\AVVOMIKA"
!define OLD_DESKLNK "$DESKTOP\AVVOMIKA.lnk"

Name "${APPNAME}"
OutFile "${OUTFILE}"
InstallDir "$LOCALAPPDATA\Programs\AVVOMIKA"
InstallDirRegKey HKCU "Software\AVVOMIKA" "InstallDir"
RequestExecutionLevel user
SetCompressor /SOLID lzma
SetCompressorDictSize 64
BrandingText "${APPNAME} ${VERSION}"
VIProductVersion "${VERSION}.0"
VIAddVersionKey /LANG=1049 "ProductName" "${APPNAME}"
VIAddVersionKey /LANG=1049 "FileDescription" "Установщик ${APPNAME}"
VIAddVersionKey /LANG=1049 "FileVersion" "${VERSION}"
VIAddVersionKey /LANG=1049 "ProductVersion" "${VERSION}"
VIAddVersionKey /LANG=1049 "LegalCopyright" "AVVOMIKA, MIT"

!define MUI_ICON "${SRC}\app\${ICONFILE}"
!define MUI_UNICON "${SRC}\app\${ICONFILE}"
!define MUI_ABORTWARNING
!define MUI_FINISHPAGE_RUN
!define MUI_FINISHPAGE_RUN_TEXT "Запустить ${APPNAME}"
!define MUI_FINISHPAGE_RUN_FUNCTION LaunchApp

!insertmacro MUI_PAGE_WELCOME
!insertmacro MUI_PAGE_LICENSE "${SRC}\LICENSE.txt"
!insertmacro MUI_PAGE_DIRECTORY
!insertmacro MUI_PAGE_COMPONENTS
!insertmacro MUI_PAGE_INSTFILES
!insertmacro MUI_PAGE_FINISH

!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_COMPONENTS
!insertmacro MUI_UNPAGE_INSTFILES

!insertmacro MUI_LANGUAGE "Russian"

!define JAVAARGS '-Xmx2g -Dfile.encoding=UTF-8 -jar "$INSTDIR\app\avvomika.jar"'

Function LaunchApp
  Exec '"$INSTDIR\jre\bin\javaw.exe" ${JAVAARGS}'
FunctionEnd

Section "Программа (обязательно)" SecMain
  SectionIn RO
  ; an update replaces the old program files completely; user data lives elsewhere
  RMDir /r "$INSTDIR\jre"
  RMDir /r "$INSTDIR\app"
  SetOutPath "$INSTDIR"
  File /r "${SRC}\jre"
  File /r "${SRC}\app"
  File "${SRC}\AVVOMIKA-diagnostika.bat"
  File "${SRC}\LICENSE.txt"
  File "${SRC}\THIRD_PARTY_NOTICES.md"
  File "/oname=README.txt" "${SRC}\PROCHTI-README.txt"

  ; shortcuts of older versions (old name and old icon) are replaced by new ones
  RMDir /r "${OLD_SMDIR}"
  Delete "${OLD_DESKLNK}"
  RMDir /r "${SMDIR}"
  CreateDirectory "${SMDIR}"
  CreateShortCut "${SMDIR}\${LNKNAME}.lnk" "$INSTDIR\jre\bin\javaw.exe" '${JAVAARGS}' "$INSTDIR\app\${ICONFILE}" 0 SW_SHOWNORMAL "" "Перевод модов The Sims 4"
  CreateShortCut "${SMDIR}\${LNKNAME} (диагностика запуска).lnk" "$INSTDIR\AVVOMIKA-diagnostika.bat" "" "$INSTDIR\app\${ICONFILE}"
  CreateShortCut "${SMDIR}\Удалить ${LNKNAME}.lnk" "$INSTDIR\Uninstall.exe"

  WriteUninstaller "$INSTDIR\Uninstall.exe"
  WriteRegStr HKCU "Software\AVVOMIKA" "InstallDir" "$INSTDIR"
  WriteRegStr HKCU "${UNKEY}" "DisplayName" "${APPNAME}"
  WriteRegStr HKCU "${UNKEY}" "DisplayVersion" "${VERSION}"
  WriteRegStr HKCU "${UNKEY}" "Publisher" "AVVOMIKA"
  WriteRegStr HKCU "${UNKEY}" "DisplayIcon" "$INSTDIR\app\${ICONFILE}"
  WriteRegStr HKCU "${UNKEY}" "InstallLocation" "$INSTDIR"
  WriteRegStr HKCU "${UNKEY}" "UninstallString" '"$INSTDIR\Uninstall.exe"'
  WriteRegDWORD HKCU "${UNKEY}" "NoModify" 1
  WriteRegDWORD HKCU "${UNKEY}" "NoRepair" 1
  ${GetSize} "$INSTDIR" "/S=0K" $0 $1 $2
  WriteRegDWORD HKCU "${UNKEY}" "EstimatedSize" $0
SectionEnd

Section "Ярлык на рабочем столе" SecDesktop
  CreateShortCut "${DESKLNK}" "$INSTDIR\jre\bin\javaw.exe" '${JAVAARGS}' "$INSTDIR\app\${ICONFILE}" 0 SW_SHOWNORMAL "" "Перевод модов The Sims 4"
SectionEnd

!insertmacro MUI_FUNCTION_DESCRIPTION_BEGIN
  !insertmacro MUI_DESCRIPTION_TEXT ${SecMain} "Программа и встроенная Java. Проекты и настройки хранятся отдельно в %APPDATA%\AVVOMIKA и при обновлении не затрагиваются."
  !insertmacro MUI_DESCRIPTION_TEXT ${SecDesktop} "Значок ${LNKNAME} на рабочем столе."
!insertmacro MUI_FUNCTION_DESCRIPTION_END

Section "un.Программа" UnSecMain
  SectionIn RO
  Delete "${DESKLNK}"
  Delete "${OLD_DESKLNK}"
  RMDir /r "${SMDIR}"
  RMDir /r "${OLD_SMDIR}"
  RMDir /r "$INSTDIR\jre"
  RMDir /r "$INSTDIR\app"
  Delete "$INSTDIR\AVVOMIKA-diagnostika.bat"
  Delete "$INSTDIR\LICENSE.txt"
  Delete "$INSTDIR\THIRD_PARTY_NOTICES.md"
  Delete "$INSTDIR\README.txt"
  Delete "$INSTDIR\Uninstall.exe"
  RMDir "$INSTDIR"
  DeleteRegKey HKCU "${UNKEY}"
  DeleteRegKey HKCU "Software\AVVOMIKA"
SectionEnd

Section /o "un.Также удалить все проекты, память переводов и ключи" UnSecData
  RMDir /r "$APPDATA\AVVOMIKA"
SectionEnd

; ---- Silent update started by the app itself: "AVVOMIKA-Setup-x.y.z.exe /S"
; The app saves everything and exits right after starting the installer; wait until its files are free,
; keep the user's choice about the desktop shortcut, and start the new version when done.
Function .onInit
  ${If} ${Silent}
    ${IfNot} ${FileExists} "${DESKLNK}"
    ${AndIfNot} ${FileExists} "${OLD_DESKLNK}"
      !insertmacro UnselectSection ${SecDesktop}
    ${EndIf}
    StrCpy $1 0
    ${Do}
      ClearErrors
      ${IfNot} ${FileExists} "$INSTDIR\app\avvomika.jar"
        ${Break}
      ${EndIf}
      FileOpen $0 "$INSTDIR\app\avvomika.jar" a
      ${IfNot} ${Errors}
        FileClose $0
        ${Break}
      ${EndIf}
      Sleep 500
      IntOp $1 $1 + 1
    ${LoopUntil} $1 >= 60
  ${EndIf}
FunctionEnd

Function .onInstSuccess
  ; tell Explorer that icons changed, so the desktop and Start menu show the new picture at once
  System::Call 'shell32::SHChangeNotify(i 0x08000000, i 0, p 0, p 0)'
  ${If} ${Silent}
    Call LaunchApp
  ${EndIf}
FunctionEnd

!insertmacro MUI_UNFUNCTION_DESCRIPTION_BEGIN
  !insertmacro MUI_DESCRIPTION_TEXT ${UnSecMain} "Файлы программы и ярлыки."
  !insertmacro MUI_DESCRIPTION_TEXT ${UnSecData} "ВНИМАНИЕ: удалит все переводы, резервные копии и словари в %APPDATA%\AVVOMIKA. Сначала сделайте архив .avvproj."
!insertmacro MUI_UNFUNCTION_DESCRIPTION_END
