; Adds "Phone (MyFileShare)" to Explorer's "Send to" menu.
!macro NSIS_HOOK_POSTINSTALL
  CreateShortcut "$SENDTO\Phone (MyFileShare).lnk" "$INSTDIR\${MAINBINARYNAME}.exe" "--send"
!macroend

!macro NSIS_HOOK_PREUNINSTALL
  Delete "$SENDTO\Phone (MyFileShare).lnk"
!macroend
