//go:build windows

package main

import (
	"fmt"
	"log"
	"os"
	"os/exec"
	"strings"
	"time"

	"golang.org/x/sys/windows/svc"
	"golang.org/x/sys/windows/svc/mgr"
)

const (
	ServiceName        = "v2w-service"
	ServiceDisplayName = "ProBel VPN Service"
	ServiceDescription = "Background service for ProBel (v2whitelist) TUN interface and route management"
)

type windowsService struct {
	server *TunServer
}

func (m *windowsService) Execute(args []string, r <-chan svc.ChangeRequest, changes chan<- svc.Status) (ssec bool, errno uint32) {
	const cmdsAccepted = svc.AcceptStop | svc.AcceptShutdown
	changes <- svc.Status{State: svc.StartPending}

	// Запускаем HTTP сервер и ждём реального открытия слушателя до перевода службы в Running
	readyCh := make(chan error, 1)
	errCh := make(chan error, 1)
	go func() {
		if err := m.server.StartWithReady(DefaultListenAddr, readyCh); err != nil {
			log.Printf("[v2w-service] HTTP server error: %v", err)
			select {
			case errCh <- err:
			default:
			}
		}
	}()

	if startErr := <-readyCh; startErr != nil {
		log.Printf("[v2w-service] Failed to start HTTP IPC server: %v", startErr)
		changes <- svc.Status{State: svc.Stopped}
		return false, 1
	}

	changes <- svc.Status{State: svc.Running, Accepts: cmdsAccepted}

	shutdownCh := m.server.ShutdownChan()
	for {
		select {
		case req, ok := <-r:
			if !ok {
				return false, 0
			}
			switch req.Cmd {
			case svc.Interrogate:
				changes <- req.CurrentStatus
			case svc.Stop, svc.Shutdown:
				changes <- svc.Status{State: svc.StopPending}
				m.server.RequestShutdown()
				changes <- svc.Status{State: svc.Stopped}
				return false, 0
			default:
				log.Printf("[v2w-service] Unexpected service control request #%d", req.Cmd)
			}
		case <-shutdownCh:
			log.Printf("[v2w-service] Self-shutdown requested via IPC, stopping Windows service")
			changes <- svc.Status{State: svc.StopPending}
			changes <- svc.Status{State: svc.Stopped}
			return false, 0
		case srvErr := <-errCh:
			log.Printf("[v2w-service] IPC server terminated unexpectedly: %v", srvErr)
			changes <- svc.Status{State: svc.StopPending}
			changes <- svc.Status{State: svc.Stopped}
			return false, 1
		}
	}
}

func isWindowsService() bool {
	isSvc, err := svc.IsWindowsService()
	if err != nil {
		return false
	}
	return isSvc
}

func runWindowsService(server *TunServer) error {
	return svc.Run(ServiceName, &windowsService{server: server})
}

// Разрешаем обычным (интерактивным) пользователям запускать/останавливать службу,
// чтобы GUI без UAC мог поднять её, если она остановлена.
func grantUserStartStop() {
	sddl := "D:(A;;CCLCSWRPWPDTLOCRRC;;;SY)(A;;CCDCLCSWRPWPDTLOCRSDRCWDWO;;;BA)(A;;CCLCSWLOCRRC;;;IU)(A;;RPWPLCLOCRRC;;;IU)"
	if out, err := exec.Command("sc.exe", "sdset", ServiceName, sddl).CombinedOutput(); err != nil {
		log.Printf("[v2w-service] sc sdset warning: %s (%v)", string(out), err)
	}
}

func installService() error {
	exePath, err := os.Executable()
	if err != nil {
		return err
	}

	m, err := mgr.Connect()
	if err != nil {
		return fmt.Errorf("failed to connect to Service Control Manager: %w", err)
	}
	defer m.Disconnect()

	s, err := m.OpenService(ServiceName)
	if err == nil {
		defer s.Close()
		// Служба уже зарегистрирована в системе. Проверяем путь исполняемого файла и тип запуска
		cfg, errCfg := s.Config()
		wantPath := `"` + exePath + `"`
		pathChanged := errCfg == nil && !strings.EqualFold(strings.Trim(cfg.BinaryPathName, `"`), exePath)
		startTypeChanged := errCfg == nil && cfg.StartType != mgr.StartManual

		if pathChanged {
			if st, errQ := s.Query(); errQ == nil && st.State != svc.Stopped {
				log.Printf("[v2w-service] Stopping running service to switch binary path to: %s", exePath)
				_, _ = s.Control(svc.Stop)
				for i := 0; i < 20; i++ {
					time.Sleep(200 * time.Millisecond)
					if st2, errQ2 := s.Query(); errQ2 == nil && st2.State == svc.Stopped {
						break
					}
				}
			}
		}

		if pathChanged || startTypeChanged {
			cfg.BinaryPathName = wantPath
			cfg.StartType = mgr.StartManual
			if errUpd := s.UpdateConfig(cfg); errUpd != nil {
				log.Printf("[v2w-service] Warning: failed to update service config: %v", errUpd)
			} else {
				log.Printf("[v2w-service] Updated service config (BinaryPathName=%s, StartType=Manual)", exePath)
			}
		}
		grantUserStartStop()
		// Запускаем службу, если она была остановлена (или перезапущена после смены пути)
		if startErr := s.Start(); startErr != nil {
			log.Printf("[v2w-service] Service already running or failed to start: %v", startErr)
		}
		return nil
	}

	s, err = m.CreateService(ServiceName, exePath, mgr.Config{
		DisplayName: ServiceDisplayName,
		Description: ServiceDescription,
		StartType:   mgr.StartManual,
	})
	if err != nil {
		return fmt.Errorf("failed to create service: %w", err)
	}
	defer s.Close()

	grantUserStartStop()
	if err = s.Start(); err != nil {
		log.Printf("[v2w-service] Service installed, but could not start immediately: %v", err)
	} else {
		log.Printf("[v2w-service] Service %s installed and started successfully", ServiceName)
	}
	return nil
}

func uninstallService() error {
	m, err := mgr.Connect()
	if err != nil {
		return fmt.Errorf("failed to connect to SCM: %w", err)
	}
	defer m.Disconnect()

	s, err := m.OpenService(ServiceName)
	if err != nil {
		return fmt.Errorf("service %s is not installed: %w", ServiceName, err)
	}
	defer s.Close()

	_, _ = s.Control(svc.Stop)
	time.Sleep(500 * time.Millisecond)

	err = s.Delete()
	if err != nil {
		return fmt.Errorf("failed to delete service: %w", err)
	}
	log.Printf("[v2w-service] Service %s uninstalled successfully", ServiceName)
	return nil
}

func startService() error {
	m, err := mgr.Connect()
	if err != nil {
		return err
	}
	defer m.Disconnect()

	s, err := m.OpenService(ServiceName)
	if err != nil {
		return err
	}
	defer s.Close()

	return s.Start()
}

func stopService() error {
	m, err := mgr.Connect()
	if err != nil {
		return err
	}
	defer m.Disconnect()

	s, err := m.OpenService(ServiceName)
	if err != nil {
		return err
	}
	defer s.Close()

	_, err = s.Control(svc.Stop)
	return err
}

