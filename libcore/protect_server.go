//go:build linux || android

package libcore

import (
	"errors"
	"io"
	"net"
	"os"
	"syscall"
	"time"

	"golang.org/x/sys/unix"
)

func recvProtectFd(conn *net.UnixConn) (int, error) {
	rawConn, err := conn.SyscallConn()
	if err != nil {
		return -1, err
	}
	_ = conn.SetReadDeadline(time.Now().Add(5 * time.Second))
	defer func() { _ = conn.SetReadDeadline(time.Time{}) }()

	buf := make([]byte, unix.CmsgSpace(4))
	dummy := make([]byte, 1)
	var n, oobn int
	var recvErr error

	ctrlErr := rawConn.Read(func(fd uintptr) bool {
		n, oobn, _, _, recvErr = syscall.Recvmsg(int(fd), dummy, buf, 0)
		return !errors.Is(recvErr, syscall.EAGAIN) && !errors.Is(recvErr, syscall.EWOULDBLOCK)
	})
	if ctrlErr != nil {
		return -1, ctrlErr
	}
	if recvErr != nil {
		return -1, recvErr
	}
	_ = n

	msgs, err := unix.ParseSocketControlMessage(buf[:oobn])
	if err != nil {
		return -1, err
	}
	var received []int
	for _, msg := range msgs {
		fds, parseErr := unix.ParseUnixRights(&msg)
		if parseErr != nil {
			continue
		}
		received = append(received, fds...)
	}
	if len(received) == 0 {
		return -1, errors.New("protect_server: no file descriptor received")
	}
	for _, extra := range received[1:] {
		_ = unix.Close(extra)
	}
	return received[0], nil
}

func serveProtect(path string, ctl func(int) error) (io.Closer, error) {
	_ = os.Remove(path)
	addr, err := net.ResolveUnixAddr("unix", path)
	if err != nil {
		return nil, err
	}
	listener, err := net.ListenUnix("unix", addr)
	if err != nil {
		return nil, err
	}
	if err = os.Chmod(path, 0600); err != nil {
		_ = listener.Close()
		return nil, err
	}

	go func() {
		for {
			conn, err := listener.AcceptUnix()
			if err != nil {
				return
			}
			go func(c *net.UnixConn) {
				defer c.Close()
				fd, err := recvProtectFd(c)
				if err != nil {
					_, _ = c.Write([]byte{0})
					return
				}
				defer unix.Close(fd)
				if ctl != nil {
					if ctlErr := ctl(fd); ctlErr != nil {
						_, _ = c.Write([]byte{0})
						return
					}
				}
				_, _ = c.Write([]byte{1})
			}(conn)
		}
	}()

	return listener, nil
}
