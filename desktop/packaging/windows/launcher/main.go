//go:build windows

package main

import (
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"syscall"
	"time"
	"unsafe"
)

var (
	user32          = syscall.NewLazyDLL("user32.dll")
	procMessageBoxW = user32.NewProc("MessageBoxW")
)

const (
	mbOK              = 0x00000000
	mbYesNo           = 0x00000004
	mbIconError       = 0x00000010
	mbIconQuestion    = 0x00000020
	mbIconInformation = 0x00000040
	idYes             = 6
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

func openStartupLog() (*os.File, string, string) {
	localAppData := os.Getenv("LOCALAPPDATA")
	if localAppData == "" {
		home, _ := os.UserHomeDir()
		localAppData = filepath.Join(home, "AppData", "Local")
	}
	logDir := filepath.Join(localAppData, "DandelionReader")
	if err := os.MkdirAll(logDir, 0o755); err != nil {
		return nil, "", ""
	}
	crashLogsDir := filepath.Join(logDir, "logs")
	_ = os.MkdirAll(crashLogsDir, 0o755)
	logPath := filepath.Join(logDir, "launcher.log")
	f, err := os.OpenFile(logPath, os.O_CREATE|os.O_WRONLY|os.O_TRUNC, 0o644)
	if err != nil {
		return nil, "", crashLogsDir
	}
	return f, logPath, crashLogsDir
}

func readLogSnippet(logPath string, maxBytes int) string {
	if logPath == "" {
		return ""
	}
	data, err := os.ReadFile(logPath)
	if err != nil || len(data) == 0 {
		return ""
	}
	text := strings.TrimSpace(string(data))
	if len(text) > maxBytes {
		text = text[len(text)-maxBytes:]
	}
	return text
}

func runUninstall(baseDir string) {
	ans := messageBox(
		"Uninstall Dandelion Reader",
		"Remove Dandelion Reader from this computer?\n\nYour downloaded Books and Manga under Documents\\DandelionReader will NOT be deleted.",
		mbYesNo|mbIconQuestion,
	)
	if ans != idYes {
		return
	}

	ps := `$ErrorActionPreference = 'SilentlyContinue'
Remove-Item -Force ([Environment]::GetFolderPath('Desktop') + '\Dandelion Reader.lnk')
Remove-Item -Force ([Environment]::GetFolderPath('Programs') + '\Dandelion Reader.lnk')
Remove-Item -Recurse -Force 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Uninstall\DandelionReader'
`
	_ = runHidden("powershell.exe", "-NoProfile", "-WindowStyle", "Hidden", "-Command", ps)

	// Schedule removal of install directory after this process exits
	escaped := strings.ReplaceAll(baseDir, "\"", "")
	cmd := exec.Command("cmd.exe", "/C", fmt.Sprintf(`ping 127.0.0.1 -n 3 > nul & rmdir /S /Q "%s"`, escaped))
	cmd.SysProcAttr = &syscall.SysProcAttr{HideWindow: true}
	_ = cmd.Start()

	messageBox("Dandelion Reader", "Dandelion Reader has been uninstalled.", mbOK|mbIconInformation)
}

func main() {
	exePath, err := os.Executable()
	if err != nil {
		messageBox("Dandelion Reader", "Unable to locate application directory: "+err.Error(), mbOK|mbIconError)
		os.Exit(1)
	}
	baseDir := filepath.Dir(exePath)

	for _, arg := range os.Args[1:] {
		if strings.EqualFold(arg, "--uninstall") || strings.EqualFold(arg, "/uninstall") {
			runUninstall(baseDir)
			return
		}
	}

	javaw := filepath.Join(baseDir, "runtime", "bin", "javaw.exe")
	libDir := filepath.Join(baseDir, "lib")
	libGlob := filepath.Join(libDir, "*")
	if _, err := os.Stat(javaw); err != nil {
		messageBox("Dandelion Reader", "Bundled Java runtime was not found at:\n"+javaw, mbOK|mbIconError)
		os.Exit(1)
	}
	if _, err := os.Stat(libDir); err != nil {
		messageBox("Dandelion Reader", "Application libraries were not found at:\n"+libDir, mbOK|mbIconError)
		os.Exit(1)
	}

	logFile, logPath, crashLogsDir := openStartupLog()

	args := []string{
		"-Xmx768m",
		"-XX:+UseG1GC",
		"-XX:+ExplicitGCInvokesConcurrent",
		"-XX:MaxHeapFreeRatio=25",
		"-XX:MinHeapFreeRatio=10",
		"-XX:G1PeriodicGCInterval=15000",
		"-XX:SoftRefLRUPolicyMSPerMB=50",
		"-Dskiko.gpu.resourceCacheLimit=67108864",
		"-Xrs",
		"-XX:-CreateCoredumpOnCrash",
	}
	if crashLogsDir != "" {
		args = append(args, "-XX:ErrorFile="+filepath.Join(crashLogsDir, "hs_err_pid%p.log"))
	}
	args = append(args,
		"-cp", libGlob,
		"app.dandelion.reader.desktop.MainKt",
	)
	args = append(args, os.Args[1:]...)

	// Do NOT set HideWindow=true for javaw.exe: it is already a GUI subsystem binary
	// (no console window), and SW_HIDE in STARTUPINFO can hide the initial AWT/Swing window.
	cmd := exec.Command(javaw, args...)
	cmd.Dir = baseDir

	if logFile != nil {
		cmd.Stdout = logFile
		cmd.Stderr = logFile
	}

	if err := cmd.Start(); err != nil {
		if logFile != nil {
			_ = logFile.Close()
		}
		messageBox("Dandelion Reader", "Failed to launch Dandelion Reader:\n"+err.Error(), mbOK|mbIconError)
		os.Exit(1)
	}

	// Monitor briefly for immediate startup failures so crashes never fail silently.
	done := make(chan error, 1)
	go func() {
		done <- cmd.Wait()
	}()

	select {
	case waitErr := <-done:
		if logFile != nil {
			_ = logFile.Close()
		}
		if waitErr != nil {
			snippet := readLogSnippet(logPath, 900)
			msg := "Dandelion Reader closed unexpectedly while starting."
			if snippet != "" {
				msg += "\n\n" + snippet
			}
			if logPath != "" {
				msg += "\n\nLog file:\n" + logPath
			}
			messageBox("Dandelion Reader", msg, mbOK|mbIconError)
			os.Exit(1)
		}
	case <-time.After(2500 * time.Millisecond):
		// Process is running normally; detach and let the JVM keep its inherited log handle.
		if logFile != nil {
			_ = logFile.Close()
		}
	}
}
