//go:build windows

package main

import (
	"archive/zip"
	"bytes"
	_ "embed"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"syscall"
	"time"
	"unsafe"
)

//go:embed payload.zip
var payloadZip []byte

const appVersion = "3.0.2"

var (
	user32                  = syscall.NewLazyDLL("user32.dll")
	procMessageBoxW         = user32.NewProc("MessageBoxW")
	kernel32                = syscall.NewLazyDLL("kernel32.dll")
	procOpenProcess         = kernel32.NewProc("OpenProcess")
	procWaitForSingleObject = kernel32.NewProc("WaitForSingleObject")
	procCloseHandle         = kernel32.NewProc("CloseHandle")
)

const (
	mbOK              = 0x00000000
	mbOKCancel        = 0x00000001
	mbYesNo           = 0x00000004
	mbIconError       = 0x00000010
	mbIconQuestion    = 0x00000020
	mbIconInformation = 0x00000040
	idOK              = 1
	idYes             = 6
	processSync       = 0x00100000
)

func messageBox(title, text string, flags uintptr) int {
	t, _ := syscall.UTF16PtrFromString(title)
	m, _ := syscall.UTF16PtrFromString(text)
	ret, _, _ := procMessageBoxW.Call(0, uintptr(unsafe.Pointer(m)), uintptr(unsafe.Pointer(t)), flags)
	return int(ret)
}

func runHidden(name string, args ...string) error {
	cmd := exec.Command(name, args...)
	cmd.SysProcAttr = &syscall.SysProcAttr{HideWindow: true}
	return cmd.Run()
}

func waitForPidExit(pid int, timeoutMs uint32) {
	if pid <= 0 {
		return
	}
	handle, _, _ := procOpenProcess.Call(processSync, 0, uintptr(pid))
	if handle != 0 {
		_, _, _ = procWaitForSingleObject.Call(handle, uintptr(timeoutMs))
		_, _, _ = procCloseHandle.Call(handle)
	}
	// Give Windows a brief moment to release file handles on jars/runtime
	time.Sleep(350 * time.Millisecond)
}

func extractZip(data []byte, destDir string) error {
	r, err := zip.NewReader(bytes.NewReader(data), int64(len(data)))
	if err != nil {
		return err
	}
	cleanDest := filepath.Clean(destDir) + string(os.PathSeparator)
	for _, f := range r.File {
		rel := filepath.FromSlash(f.Name)
		target := filepath.Join(destDir, rel)
		if !strings.HasPrefix(filepath.Clean(target)+string(os.PathSeparator), cleanDest) && filepath.Clean(target) != filepath.Clean(destDir) {
			return fmt.Errorf("invalid zip path: %s", f.Name)
		}
		if f.FileInfo().IsDir() {
			if err := os.MkdirAll(target, 0o755); err != nil {
				return err
			}
			continue
		}
		if err := os.MkdirAll(filepath.Dir(target), 0o755); err != nil {
			return err
		}
		rc, err := f.Open()
		if err != nil {
			return err
		}
		out, err := os.OpenFile(target, os.O_CREATE|os.O_WRONLY|os.O_TRUNC, 0o755)
		if err != nil {
			rc.Close()
			return err
		}
		_, copyErr := io.Copy(out, rc)
		closeErr := out.Close()
		rc.Close()
		if copyErr != nil {
			return copyErr
		}
		if closeErr != nil {
			return closeErr
		}
	}
	return nil
}

func parseArgs() (silentUpdate bool, waitPid int, customInstallDir string) {
	args := os.Args[1:]
	for i := 0; i < len(args); i++ {
		switch strings.ToLower(args[i]) {
		case "--silent-update", "/silent-update", "--silent", "/s":
			silentUpdate = true
		case "--wait-pid":
			if i+1 < len(args) {
				if p, err := strconv.Atoi(args[i+1]); err == nil && p > 0 {
					waitPid = p
				}
				i++
			}
		case "--install-dir":
			if i+1 < len(args) {
				customInstallDir = strings.TrimSpace(args[i+1])
				i++
			}
		}
	}
	return
}

func main() {
	silentUpdate, waitPid, customInstallDir := parseArgs()

	installDir := customInstallDir
	if installDir == "" {
		localAppData := os.Getenv("LOCALAPPDATA")
		if localAppData == "" {
			home, _ := os.UserHomeDir()
			localAppData = filepath.Join(home, "AppData", "Local")
		}
		installDir = filepath.Join(localAppData, "Programs", "DandelionReader")
	}

	if !silentUpdate {
		confirm := messageBox(
			"Dandelion Reader Setup",
			fmt.Sprintf(
				"Install Dandelion Reader %s?\n\nInstall location:\n%s\n\nAll downloaded Books and Manga are saved under Documents\\DandelionReader.\nNo administrator privileges or Java installation required.",
				appVersion,
				installDir,
			),
			mbOKCancel|mbIconInformation,
		)
		if confirm != idOK {
			return
		}
	} else if waitPid > 0 {
		waitForPidExit(waitPid, 20000)
	}

	// Clean previous lib & runtime folders on upgrade to avoid stale JARs (retry briefly if files are still releasing)
	for attempt := 0; attempt < 6; attempt++ {
		errLib := os.RemoveAll(filepath.Join(installDir, "lib"))
		errRt := os.RemoveAll(filepath.Join(installDir, "runtime"))
		if errLib == nil && errRt == nil {
			break
		}
		time.Sleep(350 * time.Millisecond)
	}
	if err := os.MkdirAll(installDir, 0o755); err != nil {
		messageBox("Dandelion Reader Setup", "Could not create install folder:\n"+err.Error(), mbOK|mbIconError)
		os.Exit(1)
	}

	var extractErr error
	for attempt := 0; attempt < 4; attempt++ {
		extractErr = extractZip(payloadZip, installDir)
		if extractErr == nil {
			break
		}
		time.Sleep(400 * time.Millisecond)
	}
	if extractErr != nil {
		messageBox("Dandelion Reader Setup", "Installation failed while extracting files:\n"+extractErr.Error(), mbOK|mbIconError)
		os.Exit(1)
	}

	exePath := filepath.Join(installDir, "DandelionReader.exe")
	iconPath := filepath.Join(installDir, "dandelion-reader.ico")

	esc := func(s string) string { return strings.ReplaceAll(s, "'", "''") }
	ps := fmt.Sprintf(`$ErrorActionPreference = 'SilentlyContinue'
$wsh = New-Object -ComObject WScript.Shell
$exe = '%s'
$dir = '%s'
$ico = '%s'

$scDesktop = $wsh.CreateShortcut(([Environment]::GetFolderPath('Desktop')) + '\Dandelion Reader.lnk')
$scDesktop.TargetPath = $exe
$scDesktop.WorkingDirectory = $dir
$scDesktop.IconLocation = "$ico,0"
$scDesktop.Description = 'Dandelion Reader'
$scDesktop.Save()

$scMenu = $wsh.CreateShortcut(([Environment]::GetFolderPath('Programs')) + '\Dandelion Reader.lnk')
$scMenu.TargetPath = $exe
$scMenu.WorkingDirectory = $dir
$scMenu.IconLocation = "$ico,0"
$scMenu.Description = 'Dandelion Reader'
$scMenu.Save()

$regPath = 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Uninstall\DandelionReader'
New-Item -Path $regPath -Force | Out-Null
Set-ItemProperty -Path $regPath -Name 'DisplayName' -Value 'Dandelion Reader'
Set-ItemProperty -Path $regPath -Name 'DisplayVersion' -Value '%s'
Set-ItemProperty -Path $regPath -Name 'Publisher' -Value 'Dandelion Reader'
Set-ItemProperty -Path $regPath -Name 'DisplayIcon' -Value $exe
Set-ItemProperty -Path $regPath -Name 'InstallLocation' -Value $dir
Set-ItemProperty -Path $regPath -Name 'UninstallString' -Value ('"' + $exe + '" --uninstall')
Set-ItemProperty -Path $regPath -Name 'NoModify' -Type DWord -Value 1
Set-ItemProperty -Path $regPath -Name 'NoRepair' -Type DWord -Value 1
`, esc(exePath), esc(installDir), esc(iconPath), appVersion)

	_ = runHidden("powershell.exe", "-NoProfile", "-WindowStyle", "Hidden", "-Command", ps)

	shouldLaunch := silentUpdate
	if !silentUpdate {
		launch := messageBox(
			"Dandelion Reader Setup",
			fmt.Sprintf("Dandelion Reader %s has been installed with Start Menu and Desktop shortcuts.\n\nLaunch Dandelion Reader now?", appVersion),
			mbYesNo|mbIconInformation,
		)
		shouldLaunch = (launch == idYes)
	}
	if shouldLaunch {
		cmd := exec.Command(exePath)
		cmd.Dir = installDir
		cmd.SysProcAttr = &syscall.SysProcAttr{HideWindow: true}
		_ = cmd.Start()
	}
}
